package dev.sandpaper.core;
import java.lang.reflect.InvocationTargetException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
public final class RenderCoreGuard {
    public interface Cores {
        int currentProcessor();
        int[] coreOfProcessor();
        boolean restrictCurrentThread(int[] allowedProcessors);
    }
    // Optional efficiency reading; a plain Cores has one class.
    interface EfficiencyClasses {
        int[] efficiencyClassOfProcessor();
    }
    private static final int MAX_FAILURES = 3;
    private static final int NONE = -1;
    private static final long GENERATION_STEP = 1L << 32;
    // Hybrid split ships off; one read per guard instance.
    private final boolean hybridSplit;
    private final Cores cores;
    private final int[] coreOfProcessor;
    private final int[] efficiencyClass;
    private final Consumer<String> report;
    private final int[][] allowedByCore;
    private final AtomicBoolean off;
    private final AtomicInteger consecutiveFailures = new AtomicInteger();
    static final class WorkerLimit {
        RenderCoreGuard guard;
        long sample;
        RenderCoreGuard indexOwner;
        int index = -1;
    }
    private static final ThreadLocal<WorkerLimit> HELD = ThreadLocal.withInitial(WorkerLimit::new);
    // Pool workers keep their limit in a thread field.
    private static WorkerLimit held() {
        if (Thread.currentThread() instanceof WorkPoolWorkerThread worker) {
            WorkerLimit mine = worker.limit;
            if (mine == null) {
                worker.limit = mine = new WorkerLimit();
            }
            return mine;
        }
        return HELD.get();
    }
    private final AtomicInteger workerIds = new AtomicInteger();
    private static volatile int workerCount;
    private static final class Plan {
        final long sample;
        final int[] all;
        final int[] low;
        final int[] rest;
        final boolean hybridActive;
        Plan(long sample, int[] all, int[] low, int[] rest, boolean hybridActive) {
            this.sample = sample;
            this.all = all;
            this.low = low;
            this.rest = rest;
            this.hybridActive = hybridActive;
        }
    }
    private volatile Plan currentPlan;
    // Publish the generation and the processor index in one write.
    private volatile long renderSample;

    public RenderCoreGuard(Cores cores, Consumer<String> report) {
        this.cores = cores;
        this.report = report;
        this.coreOfProcessor = cores.coreOfProcessor();
        int[] classes = null;
        if (cores instanceof EfficiencyClasses machine) {
            try {
                classes = machine.efficiencyClassOfProcessor();
            } catch (Throwable ignored) {
                classes = null;
            }
        }
        efficiencyClass = classes;
        hybridSplit = Boolean.getBoolean("sandpaper.hybridSplit");
        allowedByCore = hasTwoCores() ? new int[coreOfProcessor.length][] : null;
        off = new AtomicBoolean(allowedByCore == null);
    }

    private boolean hasTwoCores() {
        if (coreOfProcessor == null || coreOfProcessor.length < 2) {
            return false;
        }
        int first = NONE;
        for (int core : coreOfProcessor) {
            if (core >= 0 && first >= 0 && core != first) {
                return true;
            }
            first = core >= 0 && first < 0 ? core : first;
        }
        return false;
    }

    // Guarded by this; SMT siblings share one array.
    private int[] limitFor(int processor) {
        int[] known = allowedByCore[processor];
        if (known != null) {
            return known;
        }
        int core = coreOfProcessor[processor];
        int[] built = allowedWithout(core);
        for (int p = 0; p < coreOfProcessor.length; p++) {
            if (coreOfProcessor[p] == core) {
                allowedByCore[p] = built;
            }
        }
        return built;
    }

    // WorkPool declares its worker count before the first thread starts.
    static void declareWorkers(int count) {
        workerCount = Math.max(1, count);
    }

    public boolean isOff() {
        return off.get();
    }

    public void sampleRenderThread() {
        if (off.get()) {
            return;
        }
        int processor = cores.currentProcessor();
        if (processor < 0 || processor >= coreOfProcessor.length) {
            return;
        }
        int core = coreOfProcessor[processor];
        long previous = renderSample;
        if (core < 0 || (previous != 0L && core == coreOfProcessor[(int) previous])) {
            return;
        }
        long next = (previous & 0xFFFF_FFFF_0000_0000L) + GENERATION_STEP;
        renderSample = (next == 0L ? GENERATION_STEP : next) + processor;
    }

    int[] allowedWithout(int core) {
        int count = 0;
        for (int c : coreOfProcessor) {
            if (c >= 0 && c != core) {
                count++;
            }
        }
        int[] out = new int[count];
        int next = 0;
        for (int p = 0; p < coreOfProcessor.length; p++) {
            if (coreOfProcessor[p] >= 0 && coreOfProcessor[p] != core) {
                out[next++] = p;
            }
        }
        return out;
    }

    // Applies the current plan to this thread once per generation.
    public void beforeWorkerTask() {
        apply(held());
    }

    private void apply(WorkerLimit mine) {
        if (mine.indexOwner != this) {
            mine.indexOwner = this;
            mine.index = workerIds.getAndIncrement();
        }
        RenderCoreGuard previous = mine.guard;
        if (previous != null && previous != this && !previous.liftOwnLimit(mine)) {
            return;
        }
        if (off.get()) {
            liftOwnLimit(mine);
            return;
        }
        long sample = renderSample;
        if (sample == 0L || (mine.guard == this && mine.sample == sample)) {
            return;
        }
        boolean done;
        try {
            done = cores.restrictCurrentThread(planFor(mine.index, sample));
        } catch (Throwable failed) {
            done = false;
        }
        if (done) {
            mine.guard = this;
            mine.sample = sample;
            int before = consecutiveFailures.getAndUpdate(count -> count < MAX_FAILURES ? 0 : count);
            if (before == MAX_FAILURES || off.get()) {
                liftOwnLimit(mine);
            }
            return;
        }
        int before = consecutiveFailures.getAndUpdate(count -> Math.min(count + 1, MAX_FAILURES));
        boolean reportOff = before >= MAX_FAILURES - 1 && off.compareAndSet(false, true);
        if (off.get()) {
            liftOwnLimit(mine);
        }
        if (reportOff) {
            report.accept("Sandpaper could not keep its workers off the render thread's core " + MAX_FAILURES
                    + " times in a row; the workers now run wherever the system puts them.");
        }
    }

    private int[] planFor(int workerIndex, long sample) {
        Plan plan = currentPlan;
        if (plan == null || plan.sample != sample) {
            plan = buildPlan(sample);
        }
        if (plan.hybridActive) {
            int third = Math.max(1, workerCount / 3);
            return workerIndex < third ? plan.low : plan.rest;
        }
        return plan.all;
    }

    // Built once per render-core plan, not per task.
    private synchronized Plan buildPlan(long sample) {
        Plan plan = currentPlan;
        if (plan != null && plan.sample == sample) {
            return plan;
        }
        if (allowedByCore == null) {
            return new Plan(sample, null, null, null, false);
        }
        int processor = (int) sample;
        int[] base = limitFor(processor);
        boolean active = false;
        int[] low = null;
        int[] rest = null;
        if (hybridSplit && workerCount >= 3 && efficiencyClass != null) {
            int lowest = Integer.MAX_VALUE;
            int highest = Integer.MIN_VALUE;
            int lowCount = 0;
            for (int candidate : base) {
                int cls = classAt(candidate);
                if (cls < lowest) {
                    lowest = cls;
                    lowCount = 1;
                } else if (cls == lowest) {
                    lowCount++;
                }
                highest = Math.max(highest, cls);
            }
            if (lowest < highest) {
                low = new int[lowCount];
                rest = new int[base.length - lowCount];
                int lowIndex = 0;
                int restIndex = 0;
                for (int candidate : base) {
                    if (classAt(candidate) == lowest) {
                        low[lowIndex++] = candidate;
                    } else {
                        rest[restIndex++] = candidate;
                    }
                }
                active = low.length > 0 && rest.length > 0;
            }
        }
        plan = new Plan(sample, base, active ? low : base, active ? rest : base, active);
        currentPlan = plan;
        return plan;
    }

    private int classAt(int processor) {
        if (efficiencyClass == null || processor < 0 || processor >= efficiencyClass.length) {
            return 0;
        }
        return efficiencyClass[processor];
    }

    private boolean liftOwnLimit(WorkerLimit mine) {
        if (mine.guard != this) {
            return true;
        }
        try {
            if (cores.restrictCurrentThread(null)) {
                mine.guard = null;
                return true;
            }
        } catch (Throwable ignored) {
            return false;
        }
        return false;
    }
    public int excludedCore() {
        long sample = renderSample;
        return sample == 0L ? NONE : coreOfProcessor[(int) sample];
    }
    int generation() {
        return (int) (renderSample >>> 32);
    }
    private static volatile RenderCoreGuard installed;
    public static void install(RenderCoreGuard guard) {
        installed = guard;
        // One sample on the installing thread, normally the render thread.
        if (guard != null) {
            guard.sampleRenderThread();
        }
    }
    public static void sample() {
        RenderCoreGuard guard = installed;
        if (guard != null) {
            guard.sampleRenderThread();
        }
    }
    public static void applyWorkerPlan() {
        RenderCoreGuard guard = installed;
        WorkerLimit mine = held();
        if (guard == null) {
            if (mine.guard != null) {
                mine.guard.liftOwnLimit(mine);
            }
            return;
        }
        if (mine.guard == guard && mine.sample == guard.renderSample && !guard.off.get()) {
            return;
        }
        guard.apply(mine);
    }
    public static void beforeTask() {
        RenderCoreGuard guard = installed;
        try {
            if (guard != null) {
                guard.beforeWorkerTask();
            } else {
                WorkerLimit mine = held();
                if (mine.guard != null) {
                    mine.guard.liftOwnLimit(mine);
                }
            }
        } catch (Throwable ignored) {
            // Affinity hooks are advisory and must never break task execution.
        }
    }
    public static RenderCoreGuard forThisMachine(Consumer<String> report) {
        if ("off".equals(System.getProperty("sandpaper.keepWorkersOffRenderCore", ""))) {
            return null;
        }
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        if (!os.startsWith("windows")) {
            return null;
        }
        try {
            Cores machine = (Cores) Class.forName("dev.sandpaper.core.WindowsCores")
                    .getDeclaredConstructor().newInstance();
            RenderCoreGuard guard = new RenderCoreGuard(machine, report);
            return guard.isOff() ? null : guard;
        } catch (Throwable unavailable) {
            Throwable why = unavailable instanceof InvocationTargetException && unavailable.getCause() != null
                    ? unavailable.getCause() : unavailable;
            report.accept("Sandpaper cannot keep its workers off the render thread's core on this system (" + why
                    + "); the workers run wherever the system puts them.");
            return null;
        }
    }
}
