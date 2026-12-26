package dev.sandpaper.core;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
public final class WorkPool implements AutoCloseable {
    public static final long SHUTDOWN_GRACE_MILLIS = 1_000L;
    // Ask workers to stop at half the standard grace.
    private static final long ASK_STOP_NANOS = (SHUTDOWN_GRACE_MILLIS / 2L) * 1_000_000L;
    private static final int MAX_SKIPPED_POLLS_PER_DRAIN = 64;
    private static final String DEFAULT_THREAD_PREFIX = "sandpaper-worker-";
    private static final LongSupplier SYSTEM_CLOCK = System::nanoTime;
    private static final int RENDER_SLICE = 4;
    private static final int MAX_RENDER_RESULTS = 64;
    private static final int STATE_BITS = 2;
    private static final long STATE_MASK = 0x3L;
    private static final int GENERATION_BITS = 31;
    private static final long GENERATION_MASK = (1L << GENERATION_BITS) - 1L;

    private static final int ADMITTED = 0;
    private static final int REFUSED_STOPPED = 1;
    private static final int REFUSED_FULL = 2;
    private static final int REFUSED_START_FAILED = 3;
    private static final int REFUSED_START_REENTRY = 4;

    private static final class Task<T> implements WorkPoolPriorityQueue.Entry {
        private static final int QUEUED = 0;
        private static final int RUNNING = 1;
        private static final int FINISHED = 2;
        private static final int DONE = 3;
        private final WorkPool pool;
        private final Owner owner;
        private final Receipt receipt;
        // Header: state 2 bits, two 31-bit generations above.
        private volatile long header;
        private static final VarHandle HEADER;
        static {
            try {
                HEADER = MethodHandles.lookup().findVarHandle(Task.class, "header", long.class);
            } catch (ReflectiveOperationException error) {
                throw new ExceptionInInitializerError(error);
            }
        }
        private Consumer<T> apply;
        private Supplier<T> compute;
        private Runnable onDrop;
        private Consumer<T> onComputedDrop;
        private T value;
        private long stampNanos;
        private boolean timed;
        private volatile boolean inSubmit;
        private Priority priority;
        private volatile boolean inCompleted;
        private boolean applyFree;
        private long landedTick;
        private Task<?> nextSwept;
        Task(WorkPool pool, Owner owner, Receipt receipt, long generation,
             long ownerGeneration, Supplier<T> compute, Consumer<T> apply,
             Runnable onDrop, Consumer<T> onComputedDrop, Priority priority, long stampNanos, boolean timed) {
            this(pool, owner, receipt, generation, ownerGeneration, compute, apply,
                    onDrop, onComputedDrop, priority, stampNanos, timed, false);
        }
        Task(WorkPool pool, Owner owner, Receipt receipt, long generation,
             long ownerGeneration, Supplier<T> compute, Consumer<T> apply,
             Runnable onDrop, Consumer<T> onComputedDrop, Priority priority, long stampNanos, boolean timed,
             boolean applyFree) {
            this.pool = pool;
            this.owner = owner;
            this.receipt = receipt;
            load(generation, ownerGeneration, compute, apply, onDrop, onComputedDrop,
                    priority, stampNanos, timed, applyFree);
        }
        void load(long generation, long ownerGeneration, Supplier<T> compute, Consumer<T> apply,
                  Runnable onDrop, Consumer<T> onComputedDrop, Priority priority, long stampNanos, boolean timed) {
            load(generation, ownerGeneration, compute, apply, onDrop, onComputedDrop,
                    priority, stampNanos, timed, false);
        }
        void load(long generation, long ownerGeneration, Supplier<T> compute, Consumer<T> apply,
                  Runnable onDrop, Consumer<T> onComputedDrop, Priority priority, long stampNanos, boolean timed,
                  boolean applyFree) {
            this.compute = compute;
            this.apply = apply;
            this.onDrop = onDrop;
            this.onComputedDrop = onComputedDrop;
            this.stampNanos = stampNanos;
            this.timed = timed;
            this.priority = priority;
            this.applyFree = applyFree;
            value = null;
            inSubmit = true;
            inCompleted = false;
            nextSwept = null;
            header = pack(QUEUED, generation, ownerGeneration);
        }
        private static long pack(int state, long generation, long ownerGeneration) {
            return (state & STATE_MASK)
                    | ((generation & GENERATION_MASK) << STATE_BITS)
                    | ((ownerGeneration & GENERATION_MASK) << (STATE_BITS + GENERATION_BITS));
        }
        long generation() {
            return (header >>> STATE_BITS) & GENERATION_MASK;
        }
        long ownerGeneration() {
            return (header >>> (STATE_BITS + GENERATION_BITS)) & GENERATION_MASK;
        }
        boolean proceed(int from, int to) {
            long seen = header;
            if ((seen & STATE_MASK) != from) {
                return false;
            }
            return HEADER.compareAndSet(this, seen, (seen & ~STATE_MASK) | to);
        }
        boolean claim(int from) {
            return proceed(from, DONE);
        }
        boolean claimFinished() {
            if (!claim(FINISHED)) {
                return false;
            }
            pool.ready.decrementAndGet();
            return true;
        }
        @Override
        public Priority priority() {
            return priority;
        }
        Owner owner() {
            return owner;
        }
        Receipt receipt() {
            return receipt;
        }
        void release() {
            value = null;
            apply = null;
            compute = null;
            onDrop = null;
            onComputedDrop = null;
        }
        void dropped() {
            if (queueDropped()) {
                pool.wake();
            }
        }
        boolean queueDropped() {
            Runnable callback = onDrop;
            release();
            if (callback == null) {
                endReceipt();
                return false;
            }
            onDrop = callback;
            pool.droppedRing.offer(this);
            pool.droppedPending.incrementAndGet();
            return true;
        }
        void droppedWithValue() {
            if (queueDroppedWithValue()) {
                pool.wake();
            }
        }
        boolean queueDroppedWithValue() {
            Consumer<T> callback = onComputedDrop;
            if (callback == null) {
                return queueDropped();
            }
            T result = value;
            release();
            value = result;
            onComputedDrop = callback;
            pool.droppedRing.offer(this);
            pool.droppedPending.incrementAndGet();
            return true;
        }
        void runDrop() {
            try {
                if (onComputedDrop == null) {
                    onDrop.run();
                } else {
                    onComputedDrop.accept(value);
                }
            } finally {
                finish();
            }
        }
        void finish() {
            boolean reserved = !applyFree && (onDrop != null || onComputedDrop != null);
            release();
            endReceipt();
            if (reserved) {
                pool.callbackTasks.decrementAndGet();
            }
        }
        void runDirectDrop() {
            Runnable callback = onDrop;
            release();
            endReceipt();
            if (callback != null) {
                try {
                    callback.run();
                } catch (Throwable crashed) {
                    pool.reportDropFailure(owner, crashed);
                }
            }
        }
        void endUnrun() {
            finish();
        }
        void endReceipt() {
            if (receipt != null) {
                receipt.state = Receipt.ENDED;
            }
        }
        boolean stale() {
            return generation() != pool.epoch.get() || ownerGeneration() != owner.generation.get();
        }
        @Override
        public void run() {
            if (!proceed(QUEUED, RUNNING)) {
                return;
            }
            if (stale() || pool.stopping) {
                proceed(RUNNING, DONE);
                markDroppedUnrun(this);
                pool.cancelledBeforeRunning.incrementAndGet();
                pool.discarded.incrementAndGet();
                if (applyFree) {
                    runDirectDrop();
                } else {
                    dropped();
                }
                return;
            }
            timed = timed && pool.isTimingEnabled();
            long enteredNanos = timed ? pool.clock.getAsLong() : 0L;
            if (timed) {
                pool.queueWaitMicros.addAndGet(elapsedMicros(enteredNanos - stampNanos));
            }
            Throwable crash = null;
            Thread thread = Thread.currentThread();
            WorkPoolWorkerThread worker =
                    !owner.name().isEmpty() && thread instanceof WorkPoolWorkerThread running ? running : null;
            if (worker != null) {
                worker.begin(owner.name());
            }
            boolean warmup = apply == WARMUP;
            boolean detached = applyFree;
            pool.runningWorkers.incrementAndGet();
            try {
                value = compute.get();
            } catch (Throwable crashed) {
                crash = crashed;
            } finally {
                pool.runningWorkers.decrementAndGet();
                if (worker != null) {
                    worker.end();
                }
                compute = null;
                if (timed) {
                    stampNanos = pool.clock.getAsLong();
                    pool.computeMicros.addAndGet(elapsedMicros(stampNanos - enteredNanos));
                }
            }
            pool.finished.incrementAndGet();
            if (crash != null) {
                pool.failed.incrementAndGet();
                proceed(RUNNING, DONE);
                if (receipt != null) {
                    receipt.crashed = true;
                }
                if (detached) {
                    runDirectDrop();
                } else {
                    dropped();
                }
                pool.reportComputeFailure(owner, crash);
                return;
            }
            if (detached) {
                proceed(RUNNING, DONE);
                finish();
                return;
            }
            if (stale()) {
                proceed(RUNNING, DONE);
                pool.discarded.incrementAndGet();
                droppedWithValue();
                return;
            }
            if (warmup) {
                proceed(RUNNING, DONE);
                finish();
                return;
            }
            if (!pool.reserveApplySlot()) {
                proceed(RUNNING, DONE);
                pool.discarded.incrementAndGet();
                pool.reportOverflowOnce();
                droppedWithValue();
                return;
            }
            if (stale()) {
                proceed(RUNNING, DONE);
                pool.awaiting.decrementAndGet();
                pool.discarded.incrementAndGet();
                droppedWithValue();
                return;
            }
            inCompleted = true;
            proceed(RUNNING, FINISHED);
            pool.ready.incrementAndGet();
            pool.offerResult(this);
            if (stale()) {
                if (claimFinished()) {
                    pool.removeResult(this);
                    inCompleted = false;
                    pool.awaiting.decrementAndGet();
                    pool.discarded.incrementAndGet();
                    droppedWithValue();
                }
                return;
            }
            pool.wake();
        }
        void apply() {
            apply.accept(value);
        }
    }
    public static final class Receipt {
        private static final int IDLE = 0;
        private static final int ACTIVE = 1;
        private static final int ENDED = 2;
        private static final int REARMING = 3;
        private static final VarHandle STATE;
        static {
            try {
                STATE = MethodHandles.lookup().findVarHandle(Receipt.class, "state", int.class);
            } catch (ReflectiveOperationException error) {
                throw new ExceptionInInitializerError(error);
            }
        }
        private volatile int state = IDLE;
        private volatile Task<?> task;
        private volatile boolean droppedUnrun;
        public boolean isDroppedUnrun() {
            return droppedUnrun;
        }
        private volatile boolean crashed;
        public boolean isCrashed() {
            return crashed;
        }
        public boolean isEnded() {
            return state == ENDED;
        }
        public void rearm() {
            if (state == IDLE) {
                return;
            }
            if (!STATE.compareAndSet(this, ENDED, REARMING)) {
                throw new IllegalStateException("this WorkPool.Receipt's last submission has"
                        + " not ended."
                        + " Rearm once isEnded() is true, or make a new Receipt.");
            }
            droppedUnrun = false;
            crashed = false;
            state = IDLE;
        }
    }
    private final LongSupplier clock;
    private final WorkPoolWorkerThread.Factory workers;
    private volatile boolean timingEnabled;
    private final int threads;
    private final WorkPoolPriorityQueue queue;
    private final TaskRing completed;
    private final TaskRing renderCompleted;
    private final java.util.Set<String> renderOwners =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final AtomicLong tickPumps = new AtomicLong();
    private final Object pumpLock = new Object();
    private long pumpedTick = Long.MIN_VALUE;
    private final TaskRing droppedRing;
    private final AtomicBoolean draining = new AtomicBoolean();
    private final int completedCapacity;
    private final int callbackCapacity;
    private final AtomicInteger callbackTasks = new PaddedInteger();
    private final AtomicInteger droppedPending = new AtomicInteger();
    private final int queueCapacity;
    private final AtomicInteger awaiting = new PaddedInteger();
    private final AtomicInteger ready = new PaddedInteger();
    private final AtomicInteger singleItemTurn = new AtomicInteger();
    private final AtomicInteger completionReaders = new AtomicInteger();
    private final AtomicInteger completionSweeps = new AtomicInteger();
    private final AtomicBoolean overflowReported = new AtomicBoolean();
    private final AtomicBoolean submitRefusalReported = new AtomicBoolean();
    private final AtomicReference<Thread> drainer = new AtomicReference<>();
    private final AtomicBoolean offThreadDrainReported = new AtomicBoolean();
    private final AtomicReference<Runnable> onResult = new AtomicReference<>();
    private final AtomicBoolean secondWakeHookReported = new AtomicBoolean();
    private final AtomicBoolean wakeHookFailureReported = new AtomicBoolean();
    private final AtomicLong cancelledBeforeRunning = new PaddedLong();
    private final AtomicLong epoch = new AtomicLong();
    private final Thread[] workerThreads;
    private final AtomicInteger liveWorkers = new AtomicInteger();
    private final AtomicInteger runningWorkers = new AtomicInteger();
    private final AtomicInteger peakWorkers = new AtomicInteger();
    // Serializes queue admission, worker demand, and shutdown.
    private final ReentrantLock stopLock = new ReentrantLock();
    private final ThreadLocal<Boolean> constructingWorker = new ThreadLocal<>();
    private int workerCount;
    private int busyWorkers;
    private boolean startFailureReported;
    private volatile boolean stopping;
    private static final class Owner {
        private final String name;
        private final AtomicLong generation = new AtomicLong();
        private final FailureLimiter computeFailures;
        private final FailureLimiter applyFailures;
        private final FailureLimiter dropFailures;
        private final AtomicInteger completionSweeps = new AtomicInteger();
        private int admissions;
        private volatile boolean admitted;
        Owner(String name) {
            this.name = name;
            String suffix = logSuffix();
            this.computeFailures = new FailureLimiter("work pool compute" + suffix);
            this.applyFailures = new FailureLimiter("work pool apply" + suffix);
            this.dropFailures = new FailureLimiter("work pool drop" + suffix);
        }
        String name() {
            return name;
        }
        String logSuffix() {
            return name.isEmpty() ? "" : " (owner: " + name + ")";
        }
    }
    private static final class CancelQueued implements Predicate<Runnable> {
        private final Owner only;
        private final long cutoff;
        private Task<?> chain;
        private boolean queuedCallback;
        CancelQueued(Owner only, long cutoff) {
            this.only = only;
            this.cutoff = cutoff;
        }
        @Override
        public boolean test(Runnable queued) {
            if (!(queued instanceof Task<?> owned)) {
                return false;
            }
            if (only != null && owned.owner() != only) {
                return false;
            }
            boolean before = only == null ? owned.generation() != cutoff : owned.ownerGeneration() != cutoff;
            if (!before || !owned.claim(Task.QUEUED)) {
                return false;
            }
            owned.nextSwept = chain;
            chain = owned;
            return true;
        }
        // Runs the drop callbacks outside the queue lock.
        int release() {
            int count = 0;
            while (chain != null) {
                Task<?> first = chain;
                chain = first.nextSwept;
                first.nextSwept = null;
                markDroppedUnrun(first);
                if (first.applyFree) {
                    first.runDirectDrop();
                } else if (first.queueDropped()) {
                    queuedCallback = true;
                }
                count++;
            }
            return count;
        }
    }
    private static final class CancelFinished implements Predicate<Task<?>> {
        private final Owner only;
        private final long cutoff;
        private Task<?> chain;
        private int claimed;
        CancelFinished(Owner only, long cutoff) {
            this.only = only;
            this.cutoff = cutoff;
        }
        @Override
        public boolean test(Task<?> finished) {
            if (only != null && finished.owner() != only) {
                return false;
            }
            boolean before = only == null ? finished.generation() != cutoff
                    : finished.ownerGeneration() != cutoff;
            if (!before || !finished.claimFinished()) {
                return false;
            }
            finished.pool.awaiting.decrementAndGet();
            finished.nextSwept = chain;
            chain = finished;
            claimed++;
            return true;
        }
        void release() {
            while (chain != null) {
                Task<?> first = chain;
                chain = first.nextSwept;
                first.nextSwept = null;
                first.inCompleted = false;
                first.queueDroppedWithValue();
            }
        }
    }
    private static final class TaskRing {
        private final ReentrantLock lock = new ReentrantLock();
        private final Task<?>[] items;
        private int head;
        private volatile int used;
        TaskRing(int capacity) {
            items = new Task<?>[capacity];
        }
        void offer(Task<?> task) {
            lock.lock();
            try {
                if (used == items.length) {
                    throw new IllegalStateException("WorkPool ring full");
                }
                items[(head + used) % items.length] = task;
                used++;
            } finally {
                lock.unlock();
            }
        }
        Task<?> poll() {
            if (used == 0) {
                return null;
            }
            lock.lock();
            try {
                if (used == 0) {
                    return null;
                }
                Task<?> task = items[head];
                items[head] = null;
                head = (head + 1) % items.length;
                used--;
                return task;
            } finally {
                lock.unlock();
            }
        }
        Task<?> pollReady(boolean deferRenderTick, long pump) {
            if (used == 0) {
                return null;
            }
            lock.lock();
            try {
                if (used == 0) {
                    return null;
                }
                Task<?> task = items[head];
                if (deferRenderTick && task.landedTick + 1L >= pump) {
                    return null;
                }
                items[head] = null;
                head = (head + 1) % items.length;
                used--;
                return task;
            } finally {
                lock.unlock();
            }
        }
        boolean remove(Task<?> target) {
            lock.lock();
            try {
                for (int i = 0, at = head; i < used; i++, at = after(at)) {
                    int idx = at;
                    if (items[idx] == target) {
                        if (i < used - 1 - i) {
                            for (int j = i; j > 0; j--) {
                                int previous = idx == 0 ? items.length - 1 : idx - 1;
                                items[idx] = items[previous];
                                idx = previous;
                            }
                            items[head] = null;
                            head = after(head);
                        } else {
                            for (int j = i + 1; j < used; j++) {
                                int next = after(idx);
                                items[idx] = items[next];
                                idx = next;
                            }
                            items[idx] = null;
                        }
                        used--;
                        return true;
                    }
                }
                return false;
            } finally {
                lock.unlock();
            }
        }
        boolean isEmpty() {
            return used == 0;
        }
        private int after(int at) {
            return at + 1 == items.length ? 0 : at + 1;
        }
        // Removes matches in place, keeping the order of the rest.
        int removeIf(Predicate<Task<?>> filter) {
            lock.lock();
            try {
                int kept = 0;
                int removed = 0;
                int from = head;
                int to = head;
                for (int read = 0; read < used; read++) {
                    Task<?> task = items[from];
                    from = after(from);
                    if (filter.test(task)) {
                        removed++;
                    } else {
                        items[to] = task;
                        to = after(to);
                        kept++;
                    }
                }
                for (int i = kept; i < used; i++) {
                    items[to] = null;
                    to = after(to);
                }
                used = kept;
                return removed;
            } finally {
                lock.unlock();
            }
        }
    }
    private final java.util.concurrent.ConcurrentHashMap<String, Owner> owners =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final Owner unowned = new Owner("");
    private final AtomicLong submitted = new PaddedLong();
    private final AtomicLong finished = new PaddedLong();
    private final AtomicLong failed = new PaddedLong();
    private final AtomicLong applied = new PaddedLong();
    private final AtomicLong rejected = new PaddedLong();
    private final AtomicLong discarded = new PaddedLong();
    private final AtomicLong queueWaitMicros = new PaddedLong();
    private final AtomicLong computeMicros = new PaddedLong();
    private final AtomicLong applyWaitMicros = new PaddedLong();
    private final AtomicLong applyAttempts = new PaddedLong();
    public static int defaultThreads() {
        return Background.threads();
    }
    static final int DEFAULT_QUEUE_CAPACITY = 256;
    public WorkPool() {
        this(defaultThreads(), DEFAULT_QUEUE_CAPACITY);
    }
    public WorkPool(int threads, int queueSize) {
        this(threads, queueSize, DEFAULT_THREAD_PREFIX);
    }
    public WorkPool(int threads, int queueSize, String threadPrefix) {
        this(threads, queueSize, SYSTEM_CLOCK, threadPrefix);
    }
    WorkPool(int threads, int queueSize, LongSupplier clock) {
        this(threads, queueSize, clock, DEFAULT_THREAD_PREFIX);
    }
    // keepAlive is accepted and ignored; workers live for pool life.
    WorkPool(int threads, int queueSize, LongSupplier clock, long keepAlive, TimeUnit unit) {
        this(threads, queueSize, clock, DEFAULT_THREAD_PREFIX);
    }
    private WorkPool(int threads, int queueSize, LongSupplier clock, String threadPrefix) {
        if (threads < 1) {
            throw new IllegalArgumentException("threads must be >= 1, was " + threads);
        }
        if (queueSize < 1) {
            throw new IllegalArgumentException("queueSize must be >= 1, was " + queueSize);
        }
        this.clock = Objects.requireNonNull(clock, "clock");
        timingEnabled = clock != SYSTEM_CLOCK;
        workers = new WorkPoolWorkerThread.Factory(Objects.requireNonNull(threadPrefix, "threadPrefix"));
        this.threads = threads;
        queue = new WorkPoolPriorityQueue(queueSize, stopLock);
        RenderCoreGuard.declareWorkers(threads);
        completedCapacity = (int) Math.min(Integer.MAX_VALUE, (long) threads + queueSize);
        callbackCapacity = (int) Math.min(Integer.MAX_VALUE, 2L * completedCapacity);
        queueCapacity = queueSize;
        completed = new TaskRing(completedCapacity);
        renderCompleted = new TaskRing(completedCapacity);
        droppedRing = new TaskRing(callbackCapacity);
        workerThreads = new Thread[threads];
    }
    public void setTimingEnabled(boolean enabled) {
        timingEnabled = enabled;
    }
    private boolean isTimingEnabled() {
        return timingEnabled || CoreLog.isVerbose();
    }
    public int queueCapacity() {
        return queueCapacity;
    }
    public <T> boolean submit(Supplier<T> compute, Consumer<T> apply) {
        return submitAs("", Priority.NORMAL, compute, apply, null, null, null);
    }
    public <T> boolean submit(Supplier<T> compute, Consumer<T> apply, Runnable onDrop) {
        return submitAs("", Priority.NORMAL, compute, apply, null, Objects.requireNonNull(onDrop, "onDrop"),
                null);
    }
    public <T> boolean submit(Supplier<T> compute, Consumer<T> apply, Runnable onDrop,
                              Consumer<T> onComputedDrop) {
        return submitAs("", Priority.NORMAL, compute, apply, null, Objects.requireNonNull(onDrop, "onDrop"),
                Objects.requireNonNull(onComputedDrop, "onComputedDrop"));
    }
    public <T> boolean submit(Supplier<T> compute, Consumer<T> apply, Receipt receipt) {
        Objects.requireNonNull(receipt, "receipt");
        return submitAs("", Priority.NORMAL, compute, apply, receipt, null, null);
    }
    public <T> boolean submit(String owner, Supplier<T> compute, Consumer<T> apply) {
        checkOwner(owner);
        return submitAs(owner, Priority.NORMAL, compute, apply, null, null, null);
    }
    public <T> boolean submit(String owner, Supplier<T> compute, Consumer<T> apply,
                              Receipt receipt) {
        Objects.requireNonNull(receipt, "receipt");
        checkOwner(owner);
        return submitAs(owner, Priority.NORMAL, compute, apply, receipt, null, null);
    }
    public <T> boolean submit(String owner, Supplier<T> compute, Consumer<T> apply,
                              Receipt receipt, Runnable onDrop, Consumer<T> onComputedDrop) {
        checkOwner(owner);
        return submitAs(owner, Priority.NORMAL, compute, apply, receipt,
                Objects.requireNonNull(onDrop, "onDrop"),
                Objects.requireNonNull(onComputedDrop, "onComputedDrop"));
    }
    private static final Consumer<Void> WARMUP = ignored -> { };

    boolean submitWarmup(Runnable work) {
        return submitAs("", Priority.LOW, () -> {
            work.run();
            return null;
        }, WARMUP, null, null, null);
    }

    public <T> boolean submit(Priority priority, Supplier<T> compute, Consumer<T> apply) {
        return submitAs("", priority, compute, apply, null, null, null);
    }
    public <T> boolean submit(String owner, Priority priority, Supplier<T> compute, Consumer<T> apply) {
        checkOwner(owner);
        return submitAs(owner, priority, compute, apply, null, null, null);
    }
    public <T> boolean submit(String owner, Priority priority, Supplier<T> compute, Consumer<T> apply,
                              Receipt receipt, Runnable onDrop, Consumer<T> onComputedDrop) {
        checkOwner(owner);
        return submitAs(owner, priority, compute, apply, receipt,
                Objects.requireNonNull(onDrop, "onDrop"), Objects.requireNonNull(onComputedDrop, "onComputedDrop"));
    }
    /**
     * Runs worker-only work on a pool worker without reserving or pushing into the render-thread completed ring.
     */
    public boolean execute(String owner, Runnable work) {
        return execute(owner, Priority.NORMAL, work, null);
    }
    public boolean execute(String owner, Priority priority, Runnable work) {
        return execute(owner, priority, work, null);
    }
    /**
     * Runs worker-only work without touching the completed ring or render wake hook. If the task is refused,
     * cancelled before starting, or throws, {@code onDrop} (when non-null) runs directly on that thread once.
     */
    public boolean execute(String owner, Priority priority, Runnable work, Runnable onDrop) {
        return execute(owner, priority, work, onDrop, true);
    }
    private boolean execute(String owner, Priority priority, Runnable work, Runnable onDrop, boolean reportRefusal) {
        checkOwner(owner);
        Objects.requireNonNull(priority, "priority");
        Objects.requireNonNull(work, "work");
        if (stopping) {
            refuse(REFUSED_STOPPED, reportRefusal);
            dropWithoutAdmission(owner, onDrop);
            return false;
        }
        long generation = epoch.get();
        boolean timed = isTimingEnabled();
        long stampNanos = timed ? clock.getAsLong() : 0L;
        Owner resolvedOwner = ownerFor(owner);
        long ownerGeneration = resolvedOwner.generation.get();
        Task<Void> task = new Task<>(this, resolvedOwner, null, generation, ownerGeneration,
                () -> {
                    work.run();
                    return null;
                }, null, onDrop, null, priority, stampNanos, timed, true);
        try {
            int admission = enqueue(task);
            if (admission == ADMITTED) {
                finishAdmission(resolvedOwner, true);
                if (submitRefusalReported.get()) {
                    submitRefusalReported.set(false);
                }
                return true;
            }
            task.claim(Task.QUEUED);
            task.release();
            finishAdmission(resolvedOwner, false);
            refuse(admission, reportRefusal);
            invokeDirectDrop(resolvedOwner, onDrop);
            return false;
        } finally {
            task.inSubmit = false;
        }
    }
    private void dropWithoutAdmission(String ownerName, Runnable onDrop) {
        if (onDrop == null) {
            return;
        }
        Owner owner = ownerFor(ownerName);
        invokeDirectDrop(owner, onDrop);
        finishAdmission(owner, false);
    }
    private void invokeDirectDrop(Owner owner, Runnable onDrop) {
        if (onDrop == null) {
            return;
        }
        try {
            onDrop.run();
        } catch (Throwable crashed) {
            reportDropFailure(owner, crashed);
        }
    }
    /**
     * Deadlock-free caller-participating parallel loop. Dispatches up to currently idle pool workers as apply-free
     * helpers; the calling thread executes shards alongside them and waits only for helpers that already claimed a
     * shard. Safe to invoke from inside pool worker threads even at full pool saturation.
     */
    public void runParallel(String owner, Priority priority, int count, IntConsumer task) {
        runParallel(owner, priority, count, task, Integer.MAX_VALUE);
    }
    public void runParallel(String owner, Priority priority, int count, IntConsumer task, int maxHelpers) {
        checkOwner(owner);
        Objects.requireNonNull(priority, "priority");
        Objects.requireNonNull(task, "task");
        if (count <= 0) {
            return;
        }
        if (count == 1 || maxHelpers <= 0 || stopping) {
            for (int i = 0; i < count; i++) {
                task.accept(i);
            }
            return;
        }
        int idle = Math.max(0, threads - runningWorkers.get());
        int helpers = Math.min(count - 1, Math.min(maxHelpers, idle));
        if (helpers <= 0) {
            for (int i = 0; i < count; i++) {
                task.accept(i);
            }
            return;
        }
        final AtomicInteger next = new AtomicInteger(0);
        final AtomicInteger remaining = new AtomicInteger(count);
        final AtomicReference<Throwable> firstError = new AtomicReference<>();
        final Object doneLock = new Object();
        final Runnable worker = () -> {
            while (true) {
                int i = next.getAndIncrement();
                if (i >= count) {
                    return;
                }
                try {
                    if (firstError.get() == null) {
                        task.accept(i);
                    }
                } catch (Throwable t) {
                    firstError.compareAndSet(null, t);
                } finally {
                    if (remaining.decrementAndGet() == 0) {
                        synchronized (doneLock) {
                            doneLock.notifyAll();
                        }
                    }
                }
            }
        };
        for (int h = 0; h < helpers; h++) {
            if (!execute(owner, priority, worker, null, false)) {
                break;
            }
        }
        worker.run();
        boolean interrupted = false;
        synchronized (doneLock) {
            while (remaining.get() > 0) {
                try {
                    doneLock.wait();
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        Throwable err = firstError.get();
        if (err != null) {
            throw WorkPool.<RuntimeException>unchecked(err);
        }
    }
    @SuppressWarnings("unchecked")
    private static <X extends Throwable> X unchecked(Throwable failure) throws X {
        throw (X) failure;
    }
    private static void checkOwner(String owner) {
        boolean blankButNotTheUnownedSentinel = owner != null
                && owner.isBlank() && !owner.isEmpty();
        if (owner == null || blankButNotTheUnownedSentinel) {
            throw new IllegalArgumentException("owner must not be "
                    + (owner == null ? "null" : "blank")
                    + "."
                    + " Omit the owner - submit(compute, apply) - for"
                    + " unowned work.");
        }
    }
    private Owner ownerFor(String who) {
        if (who.isEmpty()) {
            return unowned;
        }
        Owner known = owners.get(who);
        if (known != null && known.admitted) {
            return known;
        }
        synchronized (owners) {
            Owner owner = owners.computeIfAbsent(who, Owner::new);
            if (!owner.admitted) {
                owner.admissions++;
            }
            return owner;
        }
    }
    private void finishAdmission(Owner owner, boolean accepted) {
        if (owner == unowned || owner.admitted) {
            return;
        }
        synchronized (owners) {
            if (accepted) {
                owner.admitted = true;
            } else if (!owner.admitted && --owner.admissions == 0) {
                owners.remove(owner.name(), owner);
            }
        }
    }
    @SuppressWarnings("unchecked")
    private <T> Task<T> keptTask(Receipt receipt, Owner owner) {
        if (receipt == null) {
            return null;
        }
        Task<?> kept = receipt.task;
        // A completed-queue reader may still hold the old task.
        if (kept == null || kept.pool != this || kept.owner != owner || kept.inSubmit
                || kept.inCompleted || owner.completionSweeps.get() != 0
                || completionSweeps.get() != 0 || completionReaders.get() != 0) {
            return null;
        }
        return (Task<T>) kept;
    }
    private <T> boolean submitAs(String who, Priority priority, Supplier<T> compute, Consumer<T> apply,
                                 Receipt receipt, Runnable onDrop, Consumer<T> onComputedDrop) {
        Objects.requireNonNull(priority, "priority");
        if (receipt != null && !Receipt.STATE.compareAndSet(receipt, Receipt.IDLE, Receipt.ACTIVE)) {
            throw new IllegalArgumentException("this WorkPool.Receipt has already been"
                    + " submitted."
                    + " Make a new Receipt per submit, or call rearm() once"
                    + " isEnded() is true.");
        }
        if (stopping) {
            if (receipt != null) {
                receipt.state = Receipt.ENDED;
            }
            return refuse(REFUSED_STOPPED);
        }
        long generation = epoch.get();
        boolean timed = isTimingEnabled();
        long stampNanos = timed ? clock.getAsLong() : 0L;
        if (onDrop != null && !reserveSlot(callbackTasks, callbackCapacity)) {
            if (receipt != null) {
                receipt.state = Receipt.ENDED;
            }
            return refuseForCallbackCapacity();
        }
        Owner owner = ownerFor(who);
        long ownerGeneration = owner.generation.get();
        Task<T> task = keptTask(receipt, owner);
        if (task == null) {
            task = new Task<>(this, owner, receipt, generation, ownerGeneration,
                    compute, apply, onDrop, onComputedDrop, priority, stampNanos, timed);
            if (receipt != null) {
                receipt.task = task;
            }
        } else {
            task.load(generation, ownerGeneration, compute, apply, onDrop, onComputedDrop,
                    priority, stampNanos, timed);
        }
        try {
            int admission = enqueue(task);
            if (admission == ADMITTED) {
                finishAdmission(owner, true);
                if (submitRefusalReported.get()) {
                    submitRefusalReported.set(false);
                }
                return true;
            }
            task.claim(Task.QUEUED);
            task.endUnrun();
            finishAdmission(owner, false);
            return refuse(admission);
        } finally {
            task.inSubmit = false;
        }
    }
    private int enqueue(Task<?> task) {
        Throwable startupFailure = null;
        stopLock.lock();
        try {
            int queued = queue.sizeLocked();
            if (stopping) {
                return REFUSED_STOPPED;
            }
            if (queued == queueCapacity) {
                return REFUSED_FULL;
            }
            if (needsWorker(queued)) {
                if (constructingWorker.get() != null) {
                    if (workerCount == 0) {
                        return REFUSED_START_REENTRY;
                    }
                    return offerTask(task);
                }
                try {
                    Thread worker = constructWorker();
                    queued = queue.sizeLocked();
                    if (!stopping && queued < queueCapacity && needsWorker(queued)) {
                        startWorker(worker);
                    }
                } catch (RuntimeException | Error failed) {
                    if (!startFailureReported) {
                        startFailureReported = true;
                        startupFailure = failed;
                    }
                }
            }
            if (stopping) {
                return REFUSED_STOPPED;
            }
            if (workerCount == 0) {
                return REFUSED_START_FAILED;
            }
            return offerTask(task);
        } finally {
            stopLock.unlock();
            if (startupFailure != null) {
                CoreLog.error("Work pool could not start a worker", startupFailure);
            }
        }
    }
    private int offerTask(Task<?> task) {
        submitted.incrementAndGet();
        if (!queue.offerLocked(task)) {
            submitted.decrementAndGet();
            return REFUSED_FULL;
        }
        return ADMITTED;
    }
    private boolean needsWorker(int queued) {
        return workerCount < threads && queued >= workerCount - busyWorkers;
    }

    private Thread constructWorker() {
        constructingWorker.set(Boolean.TRUE);
        // Inherited thread locals can call back into the pool.
        stopLock.unlock();
        try {
            return workers.newThread(this::workLoop);
        } finally {
            stopLock.lock();
            constructingWorker.remove();
        }
    }

    private void startWorker(Thread worker) {
        int live = liveWorkers.incrementAndGet();
        try {
            worker.start();
        } catch (RuntimeException | Error failed) {
            liveWorkers.decrementAndGet();
            throw failed;
        }
        workerThreads[workerCount] = worker;
        workerCount++;
        startFailureReported = false;
        peakWorkers.accumulateAndGet(live, Math::max);
    }
    private Runnable nextTask(boolean wasBusy) {
        stopLock.lock();
        try {
            if (wasBusy) {
                busyWorkers--;
            }
            Runnable next;
            while ((next = queue.pollLocked()) == null) {
                if (stopping) {
                    return null;
                }
                try {
                    queue.awaitLocked();
                } catch (InterruptedException interrupted) {
                    if (stopping) {
                        return null;
                    }
                }
            }
            busyWorkers++;
            return next;
        } finally {
            stopLock.unlock();
        }
    }
    private static void applyWorkerPlanSafely() {
        try {
            RenderCoreGuard.applyWorkerPlan();
        } catch (Throwable failed) {
            CoreLog.error("Work pool could not apply the worker affinity plan", failed);
        }
    }

    private void workLoop() {
        try {
            applyWorkerPlanSafely();
            boolean wasBusy = false;
            Runnable next;
            while ((next = nextTask(wasBusy)) != null) {
                wasBusy = true;
                applyWorkerPlanSafely();
                try {
                    next.run();
                } catch (Throwable ignored) {
                    // Keep the worker alive if a task throws.
                }
            }
        } finally {
            liveWorkers.decrementAndGet();
        }
    }
    private boolean refuse(int admission) {
        return refuse(admission, true);
    }
    private boolean refuse(int admission, boolean report) {
        rejected.incrementAndGet();
        if (report && admission != REFUSED_START_FAILED) {
            reportSubmitRefusalOnce(admission);
        }
        return false;
    }
    private boolean refuseForCallbackCapacity() {
        rejected.incrementAndGet();
        if (submitRefusalReported.compareAndSet(false, true)) {
            CoreLog.error("Sandpaper's work pool has too many jobs with pending cleanup."
                    + " Drain results before submitting more work.", null);
        }
        return false;
    }
    private void reportSubmitRefusalOnce(int admission) {
        if (!submitRefusalReported.compareAndSet(false, true)) {
            return;
        }
        String cause = switch (admission) {
            case REFUSED_STOPPED -> " The pool has been stopped. It takes no more work.";
            case REFUSED_FULL -> " Its queue waiting for a worker is full. Give the pool more workers, or submit less.";
            case REFUSED_START_REENTRY -> " Its first worker is still being constructed on this thread.";
            default -> throw new IllegalArgumentException("Unknown admission result: " + admission);
        };
        CoreLog.error("Sandpaper's work pool refused a piece of work;"
                + " it was never run." + cause, null);
    }
    private static void markDroppedUnrun(Runnable task) {
        if (task instanceof Task<?> owned && owned.receipt() != null) {
            owned.receipt().droppedUnrun = true;
        }
    }
    private static long elapsedMicros(long elapsedNanos) {
        return Math.max(0L, elapsedNanos) / 1_000L;
    }
    public boolean hasPending() {
        return ready.get() > 0 || droppedPending.get() > 0;
    }
    public boolean hasPendingDrops() {
        return droppedPending.get() > 0;
    }
    public boolean isStopping() {
        return stopping;
    }
    public void wakeOnResult(Runnable hook) {
        if (hook == null) {
            onResult.set(null);
            return;
        }
        if (!onResult.compareAndSet(null, hook)) {
            Runnable held = onResult.get();
            if (held != null && held != hook) {
                reportSecondWakeHook(held, hook);
            }
        }
    }
    private void reportSecondWakeHook(Runnable held, Runnable offered) {
        if (!secondWakeHookReported.compareAndSet(false, true)) {
            return;
        }
        CoreLog.error("Sandpaper's WorkPool.wakeOnResult was called a second time, by "
                + offered.getClass().getName() + ", while " + held.getClass().getName()
                + " already held the slot."
                + " The first registration is kept; this one is ignored."
                + " Give your caller its own WorkPool.",
                new IllegalStateException("second WorkPool.wakeOnResult from "
                        + offered.getClass().getName()));
    }
    private void wake() {
        Runnable hook = onResult.get();
        if (hook == null) {
            return;
        }
        try {
            hook.run();
        } catch (Throwable crashed) {
            reportWakeHookFailureOnce(crashed);
        }
    }
    private void reportWakeHookFailureOnce(Throwable crashed) {
        if (!wakeHookFailureReported.compareAndSet(false, true)) {
            return;
        }
        CoreLog.error("Sandpaper's work pool wake hook threw."
                + " A paused drain may stay paused."
                + " Fix the caller named in the trace.",
                crashed);
    }
    private boolean reserveApplySlot() {
        return reserveSlot(awaiting, completedCapacity);
    }
    private static boolean reserveSlot(AtomicInteger slots, int capacity) {
        int held = slots.get();
        while (held < capacity) {
            if (slots.compareAndSet(held, held + 1)) {
                return true;
            }
            held = slots.get();
        }
        return false;
    }
    private void reportOverflowOnce() {
        if (!overflowReported.compareAndSet(false, true)) {
            return;
        }
        CoreLog.error("Sandpaper's work pool is holding its cap of " + completedCapacity
                + " finished result(s); this one is dropped."
                + " Submit less.", null);
    }
    private void reportComputeFailure(Owner owner, Throwable crash) {
        long verdict = owner.computeFailures.admit(clock.getAsLong());
        if (verdict == 0L) {
            CoreLog.error("Work pool task failed; its result is dropped" + owner.logSuffix(), crash);
        } else if (verdict > 0L) {
            CoreLog.error(owner.computeFailures.key() + ": " + verdict + " more in the last 60 s;"
                    + " latest: Work pool task failed; its result is dropped"
                    + owner.logSuffix(), crash);
        }
    }
    private void reportApplyFailure(Owner owner, Throwable crashed) {
        long verdict = owner.applyFailures.admit(clock.getAsLong());
        if (verdict == 0L) {
            CoreLog.error("A Sandpaper work pool result could not be applied; the consumer threw."
                    + " The result is dropped."
                    + " Fix the consumer named in the trace." + owner.logSuffix(), crashed);
        } else if (verdict > 0L) {
            CoreLog.error(owner.applyFailures.key() + ": " + verdict + " more in the last 60 s;"
                    + " latest: A Sandpaper work pool result could not be applied;"
                    + " the consumer threw. The result is dropped."
                    + " Fix the consumer named in the trace." + owner.logSuffix(), crashed);
        }
    }
    private void captureOrReportDrainer() {
        Thread owner = drainer.get();
        Thread caller = Thread.currentThread();
        if (owner == caller) {
            return;
        }
        if (tookTheDrain(owner, caller)) {
            return;
        }
        if (!offThreadDrainReported.compareAndSet(false, true)) {
            return;
        }
        Thread holder = drainer.get();
        CoreLog.error("Sandpaper's WorkPool.drainCompleted was called from thread '"
                + caller.getName() + "', already drained by '"
                + holder.getName() + "'."
                + " Drain from one thread,"
                + " or give this caller its own WorkPool.",
                new IllegalStateException("off-thread WorkPool.drainCompleted from "
                        + caller.getName()));
    }
    boolean tookTheDrain(Thread seen, Thread caller) {
        if (seen != null && seen.isAlive()) {
            return false;
        }
        return drainer.compareAndSet(seen, caller);
    }
    private int drainDroppedCallbacks(int maxItems) {
        return drainDroppedCallbacks(maxItems, 0L, -1L, false);
    }

    private int drainDroppedCallbacks(int maxItems, long started, long budgetNanos, boolean madeProgress) {
        int ran = 0;
        while (ran < maxItems) {
            if ((madeProgress || ran != 0) && spentRenderBudget(started, budgetNanos)) {
                break;
            }
            Task<?> dropped = (Task<?>) droppedRing.poll();
            if (dropped == null) {
                break;
            }
            droppedPending.decrementAndGet();
            ran++;
            try {
                dropped.runDrop();
            } catch (Throwable crashed) {
                reportDropFailure(dropped.owner(), crashed);
            }
        }
        return ran;
    }
    private void reportDropFailure(Owner owner, Throwable crashed) {
        long verdict = owner.dropFailures.admit(clock.getAsLong());
        if (verdict == 0L) {
            CoreLog.error("Work pool drop callback failed" + owner.logSuffix(), crashed);
        } else if (verdict > 0L) {
            CoreLog.error(owner.dropFailures.key() + ": " + verdict
                    + " more in the last 60 s; latest: Work pool drop callback failed"
                    + owner.logSuffix(), crashed);
        }
    }
    private boolean enterClientDrain() {
        return draining.compareAndSet(false, true);
    }
    private void leaveDrain() {
        draining.set(false);
    }
    private void removeResult(Task<?> task) {
        if (renderOwners.contains(task.owner.name())) {
            if (!renderCompleted.remove(task)) {
                completed.remove(task);
            }
        } else if (!completed.remove(task)) {
            renderCompleted.remove(task);
        }
    }
    private void offerResult(Task<?> task) {
        if (renderOwners.contains(task.owner.name())) {
            task.landedTick = tickPumps.get();
            renderCompleted.offer(task);
        } else {
            completed.offer(task);
        }
    }
    public int drainDropped(int maxItems) {
        if (maxItems <= 0) {
            return 0;
        }
        captureOrReportDrainer();
        if (!enterClientDrain()) {
            return 0;
        }
        try {
            return drainDroppedCallbacks(maxItems);
        } finally {
            leaveDrain();
        }
    }
    private long pumpFor(long tickId) {
        if (tickId == Long.MIN_VALUE) {
            return tickPumps.incrementAndGet();
        }
        synchronized (pumpLock) {
            if (pumpedTick == tickId) {
                return tickPumps.get();
            }
            pumpedTick = tickId;
            return tickPumps.incrementAndGet();
        }
    }
    public int drainCompleted(int maxItems) {
        return drainCompleted(maxItems, Long.MIN_VALUE);
    }
    public int drainCompleted(int maxItems, long tickId) {
        captureOrReportDrainer();
        if (!enterClientDrain()) {
            return 0;
        }
        try {
            long pump = pumpFor(tickId);
            int dropAllowance = maxItems;
            if (ready.get() > 0) {
                dropAllowance = maxItems / 2;
                if (maxItems == 1 && !droppedRing.isEmpty()) {
                    dropAllowance = singleItemTurn.getAndIncrement() & 1;
                }
            }
            int droppedHere = drainDroppedCallbacks(dropAllowance);
            int allowance = maxItems - droppedHere;
            int landed = drainRing(completed, allowance, pump, false);
            landed += drainRing(renderCompleted, allowance - landed, pump, false);
            drainDroppedCallbacks(maxItems - droppedHere - landed);
            return landed;
        } finally {
            leaveDrain();
        }
    }
    // Registers an opt-in name; returns the RENDER lane drain action.
    public Runnable applyOnRender(String owner) {
        renderOwners.add(Objects.requireNonNull(owner, "owner"));
        return () -> drainRenderResults(RENDER_SLICE, -1L);
    }
    public LongConsumer applyOnRenderBudgeted(String owner) {
        renderOwners.add(Objects.requireNonNull(owner, "owner"));
        return remaining -> drainRenderResults(MAX_RENDER_RESULTS, Math.max(0L, remaining) / 2);
    }
    private void drainRenderResults(int allowance, long budgetNanos) {
        captureOrReportDrainer();
        if (renderCompleted.isEmpty() && droppedRing.isEmpty()) {
            return;
        }
        if (!enterClientDrain()) {
            return;
        }
        try {
            long started = budgetNanos >= 0L ? clock.getAsLong() : 0L;
            int attempted = drainRing(renderCompleted, allowance, tickPumps.get(), true, started, budgetNanos);
            drainDroppedCallbacks(RENDER_SLICE, started, budgetNanos, attempted != 0);
        } finally {
            leaveDrain();
        }
    }
    // Applies at most allowance results from one ring, allocation free.
    private int drainRing(TaskRing ring, int allowance, long pump, boolean renderNow, long started, long budgetNanos) {
        if (allowance <= 0) {
            return 0;
        }
        int landed = 0;
        int attempted = 0;
        long staleHere = 0L;
        long failedHere = 0L;
        int skipped = 0;
        long applyWaitHere = 0L;
        long nowNanos = 0L;
        boolean clockRead = false;
        boolean timed = isTimingEnabled();
        completionReaders.incrementAndGet();
        try {
            while (attempted < allowance && skipped < MAX_SKIPPED_POLLS_PER_DRAIN) {
                if (attempted != 0 && spentRenderBudget(started, budgetNanos)) {
                    break;
                }
                boolean checkRenderTick = !renderNow && ring == renderCompleted;
                Task<?> c = ring.pollReady(checkRenderTick, pump);
                if (c == null) {
                    if (ring == completed && overflowReported.get()) {
                        overflowReported.set(false);
                    }
                    break;
                }
                c.inCompleted = false;
                boolean claimed = c.claimFinished();
                if (!claimed) {
                    // A cancel claimed this result; its drop callback finishes it.
                    skipped++;
                    continue;
                }
                awaiting.decrementAndGet();
                if (c.stale()) {
                    c.droppedWithValue();
                    staleHere++;
                    skipped++;
                    continue;
                }
                if (timed && c.timed) {
                    if (!clockRead) {
                        nowNanos = clock.getAsLong();
                        clockRead = true;
                    }
                    long waited = nowNanos - c.stampNanos;
                    if (waited < 0) {
                        nowNanos = clock.getAsLong();
                        waited = nowNanos - c.stampNanos;
                    }
                    applyWaitHere += elapsedMicros(waited);
                }
                attempted++;
                try {
                    c.apply();
                    landed++;
                } catch (Throwable crashed) {
                    failedHere++;
                    reportApplyFailure(c.owner(), crashed);
                } finally {
                    c.finish();
                }
            }
        } finally {
            completionReaders.decrementAndGet();
            if (staleHere != 0L) {
                discarded.addAndGet(staleHere);
            }
            if (landed != 0) {
                applied.addAndGet(landed);
            }
            if (failedHere != 0L) {
                failed.addAndGet(failedHere);
            }
            if (attempted != 0) {
                applyAttempts.addAndGet(attempted);
            }
            if (applyWaitHere != 0L) {
                applyWaitMicros.addAndGet(applyWaitHere);
            }
        }
        return renderNow ? attempted : landed;
    }
    private int drainRing(TaskRing ring, int allowance, long pump, boolean renderNow) {
        return drainRing(ring, allowance, pump, renderNow, 0L, -1L);
    }
    private boolean spentRenderBudget(long started, long budgetNanos) {
        return budgetNanos >= 0L && clock.getAsLong() - started >= budgetNanos;
    }
    public int cancelAll() {
        long cutoff = nextEpoch();
        return cancel(null, cutoff);
    }
    private long nextEpoch() {
        return epoch.updateAndGet(current -> (current + 1L) & GENERATION_MASK);
    }
    private int cancel(Owner only, long cutoff) {
        CancelQueued queued = new CancelQueued(only, cutoff);
        queue.removeIf(queued);
        int neverRan = queued.release();
        cancelledBeforeRunning.addAndGet(neverRan);
        discarded.addAndGet(neverRan);
        int finished = sweepFinished(only, cutoff);
        if (queued.queuedCallback || (finished != 0 && !droppedRing.isEmpty())) {
            wake();
        }
        return neverRan + finished;
    }
    private int sweepFinished(Owner owner, long cutoff) {
        if (completed.isEmpty() && renderCompleted.isEmpty()) {
            return 0;
        }
        CancelFinished finished = new CancelFinished(owner, cutoff);
        AtomicInteger sweeps = owner == null ? completionSweeps : owner.completionSweeps;
        sweeps.incrementAndGet();
        try {
            int claimed = completed.removeIf(finished);
            claimed += renderCompleted.removeIf(finished);
            finished.release();
            discarded.addAndGet(claimed);
            return claimed;
        } finally {
            sweeps.decrementAndGet();
        }
    }
    public int cancelAllFor(String owner) {
        if (owner == null || owner.isBlank()) {
            return 0;
        }
        Owner target = owners.get(owner);
        if (target == null) {
            return 0;
        }
        long cutoff = target.generation.updateAndGet(current -> (current + 1L) & GENERATION_MASK);
        return cancel(target, cutoff);
    }
    public Stats stats() {
        int active;
        int queued;
        stopLock.lock();
        try {
            active = busyWorkers;
            queued = queue.sizeLocked();
        } finally {
            stopLock.unlock();
        }
        return new Stats(threads, liveWorkers.get(), peakWorkers.get(), active,
                queued, awaiting.get(),
                submitted.get(), finished.get(), failed.get(), applied.get(),
                rejected.get(), discarded.get(),
                queueWaitMicros.get(), computeMicros.get(), applyWaitMicros.get(),
                applyAttempts.get());
    }
    @Override
    public void close() {
        closeWithin(SHUTDOWN_GRACE_MILLIS, TimeUnit.MILLISECONDS);
    }
    public boolean closeWithin(long timeout, TimeUnit unit) {
        // Finished results are swept by the second drain.
        long started = System.nanoTime();
        long window = Math.max(0L, unit.toNanos(timeout));
        long ask = Math.min(ASK_STOP_NANOS, window);
        long askAt = started + ask;
        long deadline = started + window;
        stopLock.lock();
        try {
            stopping = true;
            queue.closeLocked();
        } finally {
            stopLock.unlock();
        }
        long cutoff = nextEpoch();
        CancelQueued queued = new CancelQueued(null, cutoff);
        queue.removeIf(queued);
        int initiallyCancelled = queued.release();
        cancelledBeforeRunning.addAndGet(initiallyCancelled);
        discarded.addAndGet(initiallyCancelled);
        boolean quiet = awaitWorkers(askAt);
        if (!quiet) {
            long unfinished = initiallyCancelled + Math.max(0L,
                    submitted.get() - finished.get() - cancelledBeforeRunning.get());
            String unfinishedOwners = workers.unfinishedOwners();
            interruptWorkers();
            if (ask < window) {
                quiet = awaitWorkers(deadline);
            }
            if (!quiet) {
                int neverStarted = initiallyCancelled;
                long interrupted = Math.max(0L, unfinished - neverStarted);
                CoreLog.error("Sandpaper's work pool was still busy "
                        + unit.toMillis(timeout) + " ms after being asked to stop; stopped anyway."
                        + " As many as " + unfinished + " task(s) had not finished,"
                        + " " + neverStarted + " of which had not started."
                        + " The other " + interrupted + " had started and"
                        + " got an interrupt: a request and not a stop, and may still finish."
                        + unfinishedOwners, null);
            }
        }
        sweepFinished(null, epoch.get());
        if (!droppedRing.isEmpty()) {
            wake();
        }
        return quiet && callbackTasks.get() == 0;
    }
    private void interruptWorkers() {
        for (Thread worker : workerThreads) {
            if (worker != null) {
                worker.interrupt();
            }
        }
    }
    private boolean awaitWorkers(long deadline) {
        try {
            for (int i = 0; i < workerCount; i++) {
                Thread worker = workerThreads[i];
                while (worker.isAlive()) {
                    long left = deadline - System.nanoTime();
                    if (left <= 0L) {
                        return false;
                    }
                    TimeUnit.NANOSECONDS.timedJoin(worker, left);
                }
            }
            return true;
        } catch (InterruptedException cutShort) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
    @SuppressWarnings({"unused", "serial"})
    private static final class PaddedLong extends AtomicLong {
        private long p0, p1, p2, p3, p4, p5, p6, p7;
    }
    @SuppressWarnings({"unused", "serial"})
    private static final class PaddedInteger extends AtomicInteger {
        private long p0, p1, p2, p3, p4, p5, p6, p7;
    }
    public record Stats(int configuredThreads, int liveThreads, int peakThreads,
                        int active, int queued, int awaitingApply,
                        long submitted, long finished, long failed, long applied,
                        long rejected, long discarded,
                        long queueWaitMicros, long computeMicros, long applyWaitMicros,
                        long applyAttempts) {
        public String threadsLine() {
            if (liveThreads > 0) {
                return liveThreads + "/" + configuredThreads + " threads";
            }
            return peakThreads > 0
                    ? "0/" + configuredThreads + " threads resting"
                    : "0/" + configuredThreads + " threads never started";
        }
    }
}
