package dev.sandpaper.core;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;
public final class Scheduler {
    private static final LongSupplier SYSTEM_CLOCK = System::nanoTime;
    private final LongSupplier clock;
    private final LaneState[] lanes;
    private final ByUrgency byUrgency = new ByUrgency();
    private static final class ByUrgency implements Comparator<Entry> {
        long now;
        @Override
        public int compare(Entry a, Entry b) {
            boolean starvedA = a.starved(now);
            boolean starvedB = b.starved(now);
            if (starvedA != starvedB) {
                return starvedA ? -1 : 1;
            }
            // Inside the starved set, lateness decides ahead of priority.
            if (starvedA) {
                long overdueA = (now - a.dueSinceNanos) - a.starvationDeadlineNanos;
                long overdueB = (now - b.dueSinceNanos) - b.starvationDeadlineNanos;
                if (overdueA != overdueB) {
                    return Long.compare(overdueB, overdueA);
                }
            }
            int byWeight = Integer.compare(b.priorityWeight, a.priorityWeight);
            if (byWeight != 0) {
                return byWeight;
            }
            int byAge = Long.compare(a.dueSinceNanos - b.dueSinceNanos, 0L);
            return byAge != 0 ? byAge : Integer.compare(a.index, b.index);
        }
    }
    // Guards lane collections and scheduler control state.
    private final ReentrantLock stateLock = new ReentrantLock();
    private volatile int registrationCount;
    private volatile long tickValuesEngaged;
    private static final VarHandle TICK_VALUES = longField(Scheduler.class, "tickValuesEngaged");
    // Release suffices: every writer holds stateLock.
    private static VarHandle longField(Class<?> owner, String name) {
        try {
            return MethodHandles.privateLookupIn(owner, MethodHandles.lookup())
                    .findVarHandle(owner, name, long.class);
        } catch (ReflectiveOperationException error) {
            throw new ExceptionInInitializerError(error);
        }
    }
    private Thread pumper;
    private int enrolledSpread;
    private long frameSpreadEngaged;
    private long frameSpreadLate;
    private long frameSpreadCompletedParts;
    private final FailureLimiter nestedPumpFailures = new FailureLimiter("Scheduler.pump");

    public int registrations() {
        return registrationCount;
    }

    private boolean isSpreadScope() {
        if (enrolledSpread != 0) {
            return true;
        }
        for (LaneState current : lanes) {
            if (current.spreadPump) {
                return true;
            }
        }
        return false;
    }

    private boolean anyLanePumping() {
        for (LaneState current : lanes) {
            if (current.pumping) {
                return true;
            }
        }
        return false;
    }

    private boolean checkSpreadOwner(String method) {
        if (pumper == null) {
            return false;
        }
        Thread caller = Thread.currentThread();
        if (pumper == caller) {
            return true;
        }
        if (!pumper.isAlive() && !anyLanePumping()) {
            pumper = caller;
            return true;
        }
        throw new IllegalStateException(method + " requires the frame-spread owner thread");
    }

    private void checkSpreadMutator(String method) {
        if (!isSpreadScope()) {
            return;
        }
        Thread caller = Thread.currentThread();
        if (pumper == caller) {
            return;
        }
        if (pumper == null || (!pumper.isAlive() && !anyLanePumping())) {
            pumper = caller;
            return;
        }
        throw new IllegalStateException(method + " requires the frame-spread owner thread");
    }

    private void reportNestedPump(Lane lane) {
        long suppressed = nestedPumpFailures.admit(sampleClock());
        if (suppressed < 0L) {
            return;
        }
        String line = "Sandpaper's Scheduler.pump was called from a job on lane "
                + lane + "; the nested call was refused.";
        if (suppressed > 0L) {
            line = nestedPumpFailures.key() + ": " + suppressed + " more in the last 60 s; latest: " + line;
        }
        logError(line, new IllegalStateException("nested Scheduler.pump on lane " + lane));
    }
    private long sampleClock() {
        if (clock == SYSTEM_CLOCK) {
            return clock.getAsLong();
        }
        stateLock.unlock();
        try {
            return clock.getAsLong();
        } finally {
            stateLock.lock();
        }
    }

    private void logError(String message, Throwable failure) {
        stateLock.unlock();
        try {
            CoreLog.error(message, failure);
        } finally {
            stateLock.lock();
        }
    }

    private void logVerbose(String message) {
        stateLock.unlock();
        try {
            CoreLog.verbose(message);
        } finally {
            stateLock.lock();
        }
    }

    public Scheduler() {
        this(SYSTEM_CLOCK);
    }

    public Scheduler(LongSupplier nanoClock) {
        this.clock = nanoClock;
        Lane[] all = Lane.values();
        this.lanes = new LaneState[all.length];
        for (int i = 0; i < all.length; i++) {
            lanes[i] = new LaneState(this);
        }
    }
    // Registers periodic work and returns its handle.
    public Handle register(JobSpec spec, Job job) {
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(job, "job");
        stateLock.lock();
        try {
            checkSpreadMutator("Scheduler.register");
            Entry e = newEntry(spec, true);
            e.job = job;
            return addPeriodic(e);
        } finally {
            stateLock.unlock();
        }
    }
    // Registers periodic work with Tick values.
    public Handle registerValues(JobSpec spec, ValuesJob job) {
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(job, "job");
        stateLock.lock();
        try {
            checkSpreadMutator("Scheduler.registerValues");
            Entry e = newEntry(spec, true);
            e.valuesJob = job;
            return addPeriodic(e);
        } finally {
            stateLock.unlock();
        }
    }
    private static Handle addPeriodic(Entry e) {
        e.lane.periodic.add(e);
        if (e.spec.hasDeadline() && !e.mustRun) {
            e.lane.deadlined++;
        }
        e.lane.pendingPeriodic.add(e);
        e.lane.owner.registrationCount++;
        return e;
    }
    // Registers sliced work for leftover budget.
    public Handle registerSliced(JobSpec spec, SlicedJob job) {
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(job, "job");
        stateLock.lock();
        try {
            checkSpreadMutator("Scheduler.registerSliced");
            Entry e = newEntry(spec, false);
            e.slicedJob = job;
            return addSliced(e);
        } finally {
            stateLock.unlock();
        }
    }
    // Registers sliced work with Tick values.
    public Handle registerSlicedValues(JobSpec spec, ValuesStep step) {
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(step, "step");
        stateLock.lock();
        try {
            checkSpreadMutator("Scheduler.registerSlicedValues");
            Entry e = newEntry(spec, false);
            e.valuesStep = step;
            return addSliced(e);
        } finally {
            stateLock.unlock();
        }
    }
    private static Handle addSliced(Entry e) {
        LaneState state = e.lane;
        if (state.listedSpread != 0 || state.parkedSpread != 0) {
            state.reserveSlicedCapacity(1);
        }
        state.sliced.add(e);
        state.owner.registrationCount++;
        state.resetSlicedWake();
        return e;
    }
    // Registers indexed parts on the spec's lane.
    public FrameSpreadHandle registerFrameSpread(JobSpec spec, int parts, int maxPumps, FramePart work) {
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(work, "work");
        if (parts < 1 || maxPumps < 1) {
            throw new IllegalArgumentException("parts and maxPumps must be positive");
        }
        stateLock.lock();
        try {
            checkSpreadMutator("Scheduler.registerFrameSpread");
            long now = sampleClock();
            checkSpreadMutator("Scheduler.registerFrameSpread");
            LaneState state = lanes[spec.lane().ordinal()];
            int index = registrationCount;
            SpreadEntry spread = new SpreadEntry(spec, index, state, parts, maxPumps, work, now);
            state.reserveSlicedCapacity(2);
            state.appendSpread(spread);
            if (pumper == null || !pumper.isAlive()) {
                pumper = Thread.currentThread();
            }
            enrolledSpread++;
            registrationCount = index + 1;
            return spread;
        } finally {
            stateLock.unlock();
        }
    }

    // Cancels all jobs matching a name, on all lanes.
    public int cancelAllFor(String owner) {
        stateLock.lock();
        try {
            checkSpreadMutator("Scheduler.cancelAllFor");
            if (owner == null || owner.isBlank()) {
                return 0;
            }
            int stopped = 0;
            for (LaneState state : lanes) {
                stopped += cancelIn(state.periodic, owner);
                stopped += cancelIn(state.sliced, owner);
                stopped += cancelParked(state, owner);
            }
            return stopped;
        } finally {
            stateLock.unlock();
        }
    }
    private static int cancelIn(ArrayList<Entry> entries, String owner) {
        int stopped = 0;
        for (int i = 0; i < entries.size(); i++) {
            Entry e = entries.get(i);
            if (e != null && (owner == null || owner.equals(e.spec.owner()))) {
                if (e.cancelLocked()) {
                    stopped++;
                }
                releaseCancelled(e);
            }
        }
        return stopped;
    }
    // Cancels every job on this scheduler.
    public int cancelAll() {
        stateLock.lock();
        try {
            checkSpreadMutator("Scheduler.cancelAll");
            int stopped = 0;
            for (LaneState state : lanes) {
                stopped += cancelIn(state.periodic, null);
                stopped += cancelIn(state.sliced, null);
                stopped += cancelParked(state, null);
            }
            return stopped;
        } finally {
            stateLock.unlock();
        }
    }
    private static int cancelParked(LaneState state, String owner) {
        int stopped = 0;
        for (SpreadEntry e = state.parkedHead; e != null; e = e.parkedNext) {
            if (owner == null || owner.equals(e.spec.owner())) {
                if (e.cancelLocked()) {
                    stopped++;
                }
                releaseCancelled(e);
            }
        }
        return stopped;
    }

    private static void releaseCancelled(ArrayList<Entry> entries) {
        for (int i = 0, end = entries.size(); i < end; i++) {
            Entry e = entries.get(i);
            if (e != null) {
                releaseCancelled(e);
            }
        }
    }

    private static void releaseCancelled(Entry e) {
        if (e.isCancelled() && !e.released) {
            if (!e.sliced) {
                e.lane.releasePhase(e.spec);
                if (!e.mustRun && e.spec.hasDeadline()) {
                    e.lane.deadlined--;
                }
            }
            e.released = true;
        }
    }

    private Entry newEntry(JobSpec spec, boolean spreadAcrossPumps) {
        long now = sampleClock();
        int index = registrationCount;
        LaneState state = lanes[spec.lane().ordinal()];
        Entry e = new Entry(spec, index, state, !spreadAcrossPumps);
        e.registeredAtNanos = now;
        if (spec.timeBased()) {
            int phase = spreadAcrossPumps ? state.claimTimePhase(spec.periodNanos()) : 0;
            e.nextDueNanos = now + Stagger.forNanos(phase, spec.periodNanos());
        } else {
            long firstPump = state.pumpCount + 1;
            long phaseIndex = spreadAcrossPumps
                    ? state.claimPhase(spec.periodPumps(), firstPump) - firstPump
                    : 0L;
            e.nextDuePump = firstPump + Stagger.forPumps(phaseIndex, spec.periodPumps());
        }
        return e;
    }
    public void pump(Lane lane, long budgetNanos) {
        Thread caller = Thread.currentThread();
        stateLock.lock();
        try {
            boolean spreadScope = isSpreadScope();
            if (spreadScope) {
                for (LaneState current : lanes) {
                    if (current.pumpingThread == caller) {
                        throw new IllegalStateException("Frame-spread scheduler call is already in progress");
                    }
                }
                if (pumper != caller && pumper != null && (pumper.isAlive() || anyLanePumping())) {
                    throw new IllegalStateException("Scheduler.pump requires the frame-spread owner thread");
                }
            }
            if (pumper == null || (!pumper.isAlive() && (!spreadScope || !anyLanePumping()))) {
                pumper = caller;
            }
            LaneState state = lanes[lane.ordinal()];
            if (state.pumping) {
                if (state.pumpingThread == caller) {
                    reportNestedPump(lane);
                }
                return;
            }
            state.pumping = true;
            state.pumpingThread = caller;
            state.spreadPump = spreadScope;
            try {
                state.pumpCount++;
                try {
                    admitFrameSpread(state);
                    pumpLane(state, budgetNanos);
                } finally {
                    if (state.deadlineHead != null) {
                        finishFrameSpreadDeadlines(state);
                    }
                    if (state.slicedNeedsCompaction) {
                        compactSliced(state, false);
                    }
                }
                reportCostsIfDue(lane, state);
            } finally {
                state.pumpingThread = null;
                state.pumping = false;
                state.spreadPump = false;
            }
        } finally {
            stateLock.unlock();
        }
    }

    private void pumpLane(LaneState state, long budgetNanos) {
        int pending = state.pendingPeriodic.size();
        long now = sampleClock();
        state.observeTime(now);
        if (state.pendingPeriodic.isEmpty() && state.periodic.isEmpty()
                && state.sliced.isEmpty() && state.changedHead == null
                && state.pumpDue.isEmpty() && state.timeDue.isEmpty() && state.cancellations == 0) {
            return;
        }
        applyPeriodicRequests(state, now);
        for (int i = 0; i < pending; i++) {
            Entry entry = state.pendingPeriodic.get(i);
            entry.indexed = true;
            if (!entry.isCancelled() && !entry.isPaused()) {
                state.schedule(entry);
            }
        }
        if (pending != 0) {
            ArrayList<Entry> registrations = state.pendingPeriodic;
            int kept = registrations.size();
            int remaining = kept - pending;
            for (int i = 0; i < remaining; i++) {
                registrations.set(i, registrations.get(i + pending));
            }
            for (int i = kept - 1; i >= remaining; i--) {
                registrations.remove(i);
            }
        }
        sweepCancelled(state);
        long spent = pumpPeriodic(state, budgetNanos, now);
        drainSliced(state, budgetNanos - spent);
    }

    private void sweepCancelled(LaneState state) {
        int swept = state.cancellations;
        if (swept == 0) {
            return;
        }
        releaseCancelled(state.periodic);
        releaseCancelled(state.sliced);
        state.periodic.removeIf(e -> e.released);
        sweepCancelledSliced(state);
        state.cancellations -= swept;
    }

    private long pumpPeriodic(LaneState state, long budgetNanos, long now) {
        collectDue(state, now);
        long spent = 0L;
        try {
            while (!state.mustRunReady.isEmpty()) {
                Entry entry = state.mustRunReady.remove();
                if (entry.due && !entry.isCancelled() && !entry.isPaused()) {
                    long counted = state.callbackNanos;
                    now = run(entry, state, now, budgetNanos - spent, true);
                    spent += state.callbackNanos - counted;
                    refreshDue(state, now);
                }
            }
            ArrayList<Entry> deferrable = state.deferrable;
            if (deferrable.size() > 1) {
                byUrgency.now = now;
                deferrable.sort(byUrgency);
            }
            boolean ranOne = false;
            for (int i = 0, end = deferrable.size(); i < end; i++) {
                Entry entry = deferrable.get(i);
                if (entry.isCancelled() || entry.isPaused() || !entry.due) {
                    continue;
                }
                if (ranOne && spent >= budgetNanos) {
                    Entry.DEFERRALS.setRelease(entry, entry.deferrals + 1L);
                    state.deferred++;
                    continue;
                }
                long before = state.callbackNanos;
                now = run(entry, state, now, Math.max(0L, budgetNanos - spent), false);
                spent += state.callbackNanos - before;
                applyPeriodicRequests(state, now);
                ranOne = true;
            }
            return escalateExpired(state, deferrable, budgetNanos, spent, now);
        } finally {
            for (int i = 0, end = state.collected.size(); i < end; i++) {
                Entry entry = state.collected.get(i);
                if (!entry.isCancelled() && !entry.isPaused()) {
                    state.schedule(entry);
                }
            }
            state.collected.clear();
            state.deferrable.clear();
            state.mustRunReady.clear();
        }
    }

    private static void refreshDue(LaneState state, long now) {
        state.observeTime(now);
        applyPeriodicRequests(state, now);
        collectDue(state, now);
    }

    private static void collectDue(LaneState state, long now) {
        collectDue(state, state.pumpDue, state.pumpCount, 0L, now);
        collectDue(state, state.timeDue, now, state.epochOf(now), now);
    }

    private static void collectDue(LaneState state, DueHeap heap, long due,
                                   long epoch, long now) {
        while (!heap.isEmpty()) {
            DueNode head = heap.peek();
            Entry entry = head.entry;
            if (head.version != entry.dueVersion) {
                heap.remove();
                state.staleDue--;
                continue;
            }
            if (head.epoch > epoch || (head.epoch == epoch && Long.compareUnsigned(head.at, due) > 0)) {
                break;
            }
            heap.remove();
            head.queued = false;
            if (entry.isCancelled() || !entry.tollPause()) {
                continue;
            }
            if (!entry.due) {
                entry.due = true;
                entry.dueSinceNanos = now;
            }
            entry.collectedPump = state.pumpCount;
            state.collected.add(entry);
            if (entry.mustRun) {
                state.mustRunReady.add(entry);
            } else {
                state.deferrable.add(entry);
            }
        }
    }

    private static void applyPeriodicRequests(LaneState state, long now) {
        while (state.changedHead != null) {
            Entry entry = state.changedHead;
            state.changedHead = entry.changedNext;
            entry.changedNext = null;
            entry.queuedChange = false;
            state.invalidate(entry);
            if (entry.isCancelled()) {
                continue;
            }
            entry.applyRetime();
            if (entry.hasRequest(Entry.EXPEDITED)) {
                entry.clearRequest(Entry.EXPEDITED);
                if (!entry.isPaused()) {
                    if (entry.timeBased) {
                        entry.nextDueNanos = now;
                    } else {
                        entry.nextDuePump = state.pumpCount;
                    }
                }
            }
            if (entry.indexed && entry.collectedPump != state.pumpCount && !entry.isPaused()) {
                state.schedule(entry);
            }
        }
        if (state.staleDue > 32 && state.staleDue > state.periodic.size()) {
            state.pumpDue.removeStale();
            state.timeDue.removeStale();
            state.staleDue = 0;
        }
    }

    private static void admitFrameSpread(LaneState state) {
        for (SpreadEntry e = state.spreadHead; e != null; e = e.spreadNext) {
            e.ready = e.active() && !e.isCancelled() && !e.isPaused();
            if (!e.ready || e.eligiblePumps == e.maxPumps) {
                continue;
            }
            Scheduler owner = state.owner;
            if (e.eligiblePumps == 0) {
                owner.frameSpreadEngaged = plus(owner.frameSpreadEngaged, 1L);
            }
            int age = ++e.eligiblePumps;
            if (e.parts <= e.maxPumps) {
                int carry = e.phase - (e.maxPumps - e.parts);
                if (carry >= 0) {
                    e.target++;
                    e.phase = carry;
                } else {
                    e.phase = carry + e.maxPumps;
                }
            } else {
                e.target = (int) (((long) age * e.parts + e.phase) / e.maxPumps);
            }
            if (age == e.maxPumps) {
                if (state.deadlineTail == null) {
                    state.deadlineHead = e;
                } else {
                    state.deadlineTail.deadlineNext = e;
                }
                state.deadlineTail = e;
            }
        }
    }

    private void finishFrameSpreadDeadlines(LaneState state) {
        while (state.deadlineHead != null) {
            SpreadEntry e = state.deadlineHead;
            state.deadlineHead = e.deadlineNext;
            e.deadlineNext = null;
            if (e.active() && e.eligiblePumps == e.maxPumps && !e.isCancelled()) {
                e.late = true;
                frameSpreadLate = plus(frameSpreadLate, 1L);
                state.appendDebt(e);
            }
        }
        state.deadlineTail = null;
    }

    private void sweepCancelledSliced(LaneState state) {
        if (state.listedSpread == 0 && state.slicedTombstones == 0) {
            state.sliced.removeIf(e -> e.released);
        } else {
            compactSliced(state, true);
        }
        for (SpreadEntry e = state.parkedHead; e != null; ) {
            SpreadEntry next = e.parkedNext;
            if (e.isCancelled()) {
                releaseCancelled(e);
                state.unlinkParked(e);
                enrolledSpread--;
                state.resetSlicedWake();
            }
            e = next;
        }
    }

    // Next retained entry after the old cursor.
    private void compactSliced(LaneState state, boolean sweepCancelled) {
        ArrayList<Entry> entries = state.sliced;
        int size = entries.size();
        int oldCursor = size == 0 ? 0 : Math.floorMod(state.slicedCursor, size);
        int successor = -1;
        int kept = 0;
        for (int i = 0; i < size; i++) {
            Entry e = entries.get(i);
            if (e == null) {
                continue;
            }
            if (sweepCancelled && e.released) {
                if (e instanceof SpreadEntry spread) {
                    state.unlinkDebt(spread);
                    state.unlinkListedSpread(spread);
                    spread.slicedIndex = -1;
                    enrolledSpread--;
                }
                continue;
            }
            if (e instanceof SpreadEntry spread) {
                if (spread.dormant) {
                    state.parkSpread(spread);
                    continue;
                }
                spread.slicedIndex = kept;
            }
            if (successor < 0 && i >= oldCursor) {
                successor = kept;
            }
            if (kept != i) {
                entries.set(kept, e);
            }
            kept++;
        }
        if (kept != size) {
            for (int i = size - 1; i >= kept; i--) {
                entries.remove(i);
            }
            state.slicedCursor = successor < 0 ? 0 : successor;
            state.resetSlicedWake();
        }
        state.slicedTombstones = 0;
        state.slicedNeedsCompaction = false;
    }

    private void drainSliced(LaneState state, long budget) {
        long remaining = budget;
        int size = state.sliced.size();
        int skipped = 0;
        int steps = 0;
        long pumpCount = state.pumpCount;
        int at = size > 0 ? Math.floorMod(state.slicedCursor, size) : 0;
        int advance = 0;
        try {
            while (remaining > 0L && size > 0 && steps < MAX_SLICE_STEPS_PER_PUMP) {
                Entry e = state.sliced.get(at);
                advance++;
                if (++at == size) {
                    at = 0;
                }
                SpreadEntry spread = e instanceof SpreadEntry part ? part : null;
                if (e == null || e.isCancelled() || e.isPaused() || e.failedOnPump == pumpCount
                        || e.yieldedOnPump == pumpCount
                        || (spread != null && !spread.readyForBudget())) {
                    if (++skipped >= size) {
                        break;
                    }
                    continue;
                }
                long before = 0L;
                if (spread != null) {
                    before = sampleClock();
                    if (spread.isCancelled() || spread.isPaused()) {
                        if (++skipped >= size) {
                            break;
                        }
                        continue;
                    }
                }
                skipped = 0;
                steps++;
                remaining -= spread == null
                        ? step(e, state, remaining)
                        : stepSpread(spread, state, remaining, before);
            }
            state.slicedCursor += advance;
            freeChunkForStarvedSliced(state);
        } finally {
            if (state.slicedNeedsCompaction) {
                state.slicedCursor = at;
            }
        }
    }
    private long step(Entry e, LaneState state, long remainingNanos) {
        long pumpCount = state.pumpCount;
        long before = sampleClock();
        return step(e, state, remainingNanos, pumpCount, before);
    }

    private long step(Entry e, LaneState state, long remainingNanos,
                      long pumpCount, long before) {
        SlicedJob slicedJob;
        ValuesStep valuesStep;
        Tick tick;
        long since;
        long pumps;
        long runIndex;
        boolean catchUp;
        long sampleBefore = before;
        long seenEpoch = 0L;
        boolean freshSample = false;
        boolean resample = false;
        int retries = 0;
        for (;;) {
            if (resample) {
                sampleBefore = sampleClock();
                freshSample = true;
                resample = false;
            }
            e.applyRetime();
            slicedJob = e.slicedJob;
            valuesStep = e.valuesStep;
            if (e.isCancelled() || (slicedJob == null && valuesStep == null)) {
                return 0L;
            }
            if (e.isPaused()) {
                e.yieldedOnPump = pumpCount;
                return 0L;
            }
            if ((e.hasRequest(Entry.RESUMED) || e.resumedSinceRun)
                    && (!freshSample || e.pauseEpoch != seenEpoch)) {
                if (retries++ >= MAX_PAUSE_RESAMPLES) {
                    e.yieldedOnPump = pumpCount;
                    return 0L;
                }
                seenEpoch = e.pauseEpoch;
                resample = true;
                continue;
            }
            if (!e.tollPause()) {
                e.yieldedOnPump = pumpCount;
                return 0L;
            }
            if (valuesStep == null) {
                tick = tickFor(e, sampleBefore, pumpCount, remainingNanos);
                since = 0L;
                pumps = 0L;
                runIndex = 0L;
                catchUp = false;
            } else {
                tick = null;
                boolean first = firstAttempt(e);
                since = elapsedNanos(e, sampleBefore, first);
                pumps = pumpsSince(e, pumpCount, first);
                runIndex = e.cleanRuns;
                catchUp = isCatchUp(e, first, since, pumps, runIndex);
            }
            e.markRunStarted(sampleBefore, pumpCount);
            break;
        }
        Step said;
        try {
            if (valuesStep != null) {
                TICK_VALUES.setRelease(this, tickValuesEngaged + 1L);
            }
            stateLock.unlock();
            try {
                if (valuesStep == null) {
                    said = slicedJob.step(tick);
                } else {
                    said = valuesStep.step(since, pumps, catchUp, remainingNanos, runIndex);
                }
            } finally {
                stateLock.lock();
            }
            if (said == null) {
                // Null result counts as YIELD.
                said = Step.YIELD;
            }
            e.recordCleanRun(sampleBefore);
        } catch (Throwable crashed) {
            e.failedOnPump = pumpCount;
            said = recordFailure(e, crashed) ? Step.DONE : Step.YIELD;
        }
        long cost = finishSliceStep(e, state, remainingNanos, sampleBefore);
        if (said == Step.DONE) {
            e.cancel();
        } else if (said == Step.YIELD) {
            e.yieldedOnPump = pumpCount;
        }
        return cost;
    }
    private long stepSpread(SpreadEntry e, LaneState state, long remainingNanos, long before) {
        long pumpCount = state.pumpCount;
        FramePart work;
        long sampleBefore = before;
        long seenEpoch = 0L;
        boolean freshSample = false;
        boolean resample = false;
        int retries = 0;
        for (;;) {
            if (resample) {
                sampleBefore = sampleClock();
                freshSample = true;
                resample = false;
            }
            ((Entry) e).applyRetime();
            work = e.work;
            if (e.isCancelled() || work == null || e.isPaused()) {
                return 0L;
            }
            if ((e.hasRequest(Entry.RESUMED) || e.resumedSinceRun)
                    && (!freshSample || e.pauseEpoch != seenEpoch)) {
                if (retries++ >= MAX_PAUSE_RESAMPLES) {
                    e.yieldedOnPump = pumpCount;
                    return 0L;
                }
                seenEpoch = e.pauseEpoch;
                resample = true;
                continue;
            }
            if (!e.tollPause()) {
                return 0L;
            }
            e.markRunStarted(sampleBefore, pumpCount);
            e.inCallback = true;
            break;
        }
        try {
            try {
                boolean committed;
                int part = e.nextPart;
                stateLock.unlock();
                try {
                    committed = work.tryRun(part);
                } finally {
                    stateLock.lock();
                }
                if (committed) {
                    e.nextPart++;
                    frameSpreadCompletedParts = plus(frameSpreadCompletedParts, 1L);
                    if (e.nextPart == e.parts) {
                        e.dormant = true;
                        state.slicedNeedsCompaction = true;
                        state.unlinkDebt(e);
                    }
                } else {
                    e.yieldedOnPump = pumpCount;
                }
                e.recordCleanRun(sampleBefore);
            } catch (Throwable crashed) {
                e.failedOnPump = pumpCount;
                recordFailure(e, crashed);
            }
            return finishSliceStep(e, state, remainingNanos, sampleBefore);
        } finally {
            e.inCallback = false;
        }
    }

    private long finishSliceStep(Entry e, LaneState state, long remainingNanos, long before) {
        long cost = sampleClock() - before;
        e.recordCost(cost, remainingNanos);
        state.ran++;
        state.callbackNanos += cost;
        return cost;
    }

    private void freeChunkForStarvedSliced(LaneState state) {
        Entry legacy = mostOverdueSliced(state);
        SpreadEntry debt = firstEligibleDebt(state);
        if (debt != null && (legacy == null || state.spreadFreeTurn)
                && grantFreeSpread(state, debt)) {
            state.unlinkDebt(debt);
            if (debt.active() && !debt.isCancelled()) {
                state.appendDebt(debt);
            }
            if (legacy != null) {
                state.spreadFreeTurn = false;
            }
            return;
        }
        if (legacy != null && grantFreeLegacy(state, legacy) && debt != null) {
            state.spreadFreeTurn = true;
        }
    }

    private boolean grantFreeLegacy(LaneState state, Entry e) {
        if (enrolledSpread != 0) {
            if (e.isCancelled() || e.isPaused()) {
                return false;
            }
            long pumpCount = state.pumpCount;
            long before = sampleClock();
            if (e.isCancelled() || e.isPaused()) {
                return false;
            }
            state.freeChunks++;
            step(e, state, 0L, pumpCount, before);
        } else {
            state.freeChunks++;
            step(e, state, 0L);
        }
        return true;
    }

    private static SpreadEntry firstEligibleDebt(LaneState state) {
        for (SpreadEntry e = state.debtHead; e != null; e = e.debtNext) {
            if (readyForFreeSpread(e, state.pumpCount)) {
                return e;
            }
        }
        return null;
    }

    private static boolean readyForFreeSpread(SpreadEntry e, long pumpCount) {
        return e.ready && e.active() && !e.isCancelled() && !e.isPaused()
                && e.lastRunPump != pumpCount && e.failedOnPump != pumpCount
                && e.yieldedOnPump != pumpCount;
    }

    private boolean grantFreeSpread(LaneState state, SpreadEntry e) {
        long before = sampleClock();
        if (!readyForFreeSpread(e, state.pumpCount)) {
            return false;
        }
        state.freeChunks++;
        stepSpread(e, state, 0L, before);
        return true;
    }

    private Entry mostOverdueSliced(LaneState state) {
        int size = state.sliced.size();
        if (size == 0 || size - state.slicedTombstones == state.listedSpread) {
            return null;
        }
        long now = sampleClock();
        if (!state.consumeSlicedRescan()
                && (!state.slicedWakeNanosArmed || now - state.slicedWakeNanos < 0L)) {
            return null;
        }
        Entry worst = null;
        long mostOverdue = 0L;
        long wake = Long.MAX_VALUE;
        for (int i = 0; i < size; i++) {
            Entry e = state.sliced.get(i);
            if (e == null || e.isCancelled()) {
                continue;
            }
            if (e.isPaused() || e instanceof SpreadEntry) {
                continue;
            }
            if (e.hasRequest(Entry.RESUMED) && !e.tollPause()) {
                continue;
            }
            long since = (e.lastRunPump == 0L ? e.registeredAtNanos : e.lastRunNanos) + e.pausedNanosSinceRun;
            long deadline = e.spec.starvationNanos();
            long delay = since + deadline - now;
            wake = Math.min(wake, delay);
            if (e.lastRunPump == state.pumpCount || e.failedOnPump == state.pumpCount) {
                continue;
            }
            long overdue = overdueNanos(since, deadline, now);
            if (overdue == NOT_OVERDUE) {
                continue;
            }
            if (worst == null || overdue > mostOverdue) {
                mostOverdue = overdue;
                worst = e;
            }
        }
        if (worst == null) {
            state.slicedWakeNanosArmed = wake != Long.MAX_VALUE;
            state.slicedWakeNanos = state.slicedWakeNanosArmed ? now + wake : Long.MAX_VALUE;
        } else {
            state.slicedRescan = true;
        }
        return worst;
    }
    private static final int MAX_SLICE_STEPS_PER_PUMP = 4096;
    private static final int MAX_PAUSE_RESAMPLES = 4;
    // Negative sentinel for not overdue.
    private static final long NOT_OVERDUE = -1L;
    // Returns overdue time in nanoseconds.
    private static long overdueNanos(long sinceNanos, long deadlineNanos, long now) {
        long waited = now - sinceNanos;
        if (waited < deadlineNanos) {
            return NOT_OVERDUE;
        }
        return waited - deadlineNanos;
    }
    private static final int ESCALATION_DRAIN_PUMPS = 13;
    private static boolean escalates(Entry e) {
        if (!e.spec.hasDeadline() || e.mustRun) {
            return false;
        }
        return e.neverDrop || e.consecutiveEscalationOverruns < MAX_CONSECUTIVE_FAILURES;
    }
    // Overdue against the escalation deadline.
    private static long escalationOverdue(Entry e, long now) {
        if (!escalates(e)) {
            return NOT_OVERDUE;
        }
        long since = e.cleanRuns == 0L ? e.registeredAtNanos : e.lastCleanRunNanos;
        return overdueNanos(since, e.spec.deadlineNanos(), now);
    }
    // Runs expired deferrable jobs outside the budget.
    private long escalateExpired(LaneState state, ArrayList<Entry> deferrable,
                                 long budgetNanos, long spent, long now) {
        if (state.deadlined == 0) {
            return spent;
        }
        int ends = deferrable.size();
        long pumpCount = state.pumpCount;
        // Backlog is recomputed every pump, before any grants.
        int backlog = 0;
        for (int i = 0; i < ends; i++) {
            Entry e = deferrable.get(i);
            if (eligibleForEscalation(e, pumpCount) && escalationOverdue(e, now) != NOT_OVERDUE) {
                backlog++;
            }
        }
        if (backlog == 0) {
            return spent;
        }
        int grants = Math.max(1, backlog / ESCALATION_DRAIN_PUMPS);
        for (int granted = 0; granted < grants; granted++) {
            Entry worst = null;
            long mostOverdue = 0L;
            for (int i = 0; i < ends; i++) {
                Entry e = deferrable.get(i);
                if (!eligibleForEscalation(e, pumpCount)) {
                    continue;
                }
                long overdue = escalationOverdue(e, now);
                if (overdue == NOT_OVERDUE) {
                    continue;
                }
                if (worst == null || overdue > mostOverdue) {
                    mostOverdue = overdue;
                    worst = e;
                }
            }
            if (worst == null) {
                // Stops when no candidate remains.
                break;
            }
            // Uses the returned time as the next now.
            long before = state.callbackNanos;
            now = run(worst, state, now, budgetNanos - spent, true);
            long cost = state.callbackNanos - before;
            applyPeriodicRequests(state, now);
            spent += cost;
            recordEscalation(worst, budgetNanos > 0L && cost > budgetNanos);
        }
        return spent;
    }
    private static boolean eligibleForEscalation(Entry e, long pumpCount) {
        return !e.isCancelled() && !e.isPaused() && e.due && e.lastRunPump != pumpCount;
    }
    // Counts escalations; reports once at the overrun cap.
    private void recordEscalation(Entry e, boolean tookTheLaneOverBudget) {
        if (!tookTheLaneOverBudget) {
            e.consecutiveEscalationOverruns = 0;
            return;
        }
        if (++e.consecutiveEscalationOverruns != MAX_CONSECUTIVE_FAILURES) {
            return;
        }
        logError("Sandpaper job '" + e.spec.label() + "' reached its overrun cap on"
                + " lane " + e.spec.lane() + ". Its declared deadline of "
                + (e.spec.deadlineNanos() / 1_000_000L) + " ms was missed "
                + MAX_CONSECUTIVE_FAILURES + " times."
                + " "
                + (e.neverDrop
                        ? "Kept."
                                + " "
                        : "Escalation is now off, deferred as an ordinary job."
                                + " ")
                + "Optimise the code or re-slice it into smaller steps.", null);
    }
    private long run(Entry e, LaneState state, long now, long remainingNanos, boolean reuseNow) {
        long sampleNow = now;
        long before;
        // The lane cannot pump again until this run returns.
        long pumpCount = state.pumpCount;
        for (int retries = 0; ; retries++) {
            long seenEpoch = e.pauseEpoch;
            before = sampleClock();
            state.observeTime(before);
            applyPeriodicRequests(state, before);
            if (e.isCancelled() || e.isPaused() || !e.due) {
                return before;
            }
            if (e.pauseEpoch != seenEpoch && retries < MAX_PAUSE_RESAMPLES) {
                continue;
            }
            if (e.pauseEpoch != seenEpoch) {
                return before;
            }
            if (!reuseNow || e.hasRequest(Entry.RESUMED) || e.resumedSinceRun) {
                sampleNow = before;
            }
            break;
        }
        e.tollPause();
        Job job = e.job;
        ValuesJob valuesJob = e.valuesJob;
        e.due = false;
        e.dueSinceNanos = 0L;
        Tick tick = null;
        long since = 0L;
        long pumps = 0L;
        long runIndex = 0L;
        boolean catchUp = false;
        if (valuesJob == null) {
            tick = tickFor(e, sampleNow, pumpCount, remainingNanos);
        } else {
            boolean first = firstAttempt(e);
            since = elapsedNanos(e, sampleNow, first);
            pumps = pumpsSince(e, pumpCount, first);
            runIndex = e.cleanRuns;
            catchUp = isCatchUp(e, first, since, pumps, runIndex);
            TICK_VALUES.setRelease(this, tickValuesEngaged + 1L);
        }
        e.markRunStarted(sampleNow, pumpCount);
        long ended;
        try {
            stateLock.unlock();
            try {
                if (valuesJob == null) {
                    job.run(tick);
                } else {
                    valuesJob.run(since, pumps, catchUp, remainingNanos, runIndex);
                }
            } finally {
                stateLock.lock();
            }
            e.recordCleanRun(sampleNow);
        } catch (Throwable crashed) {
            recordFailure(e, crashed);
        } finally {
            ended = sampleClock();
            state.observeTime(ended);
            e.applyRetime();
            e.recordCost(ended - before, remainingNanos);
            state.callbackNanos += ended - before;
            if (e.timeBased) {
                e.nextDueNanos = sampleNow + e.periodNanos;
            } else {
                e.nextDuePump = plus(pumpCount, e.periodPumps);
            }
            state.ran++;
        }
        return ended;
    }

    private boolean recordFailure(Entry e, Throwable crashed) {
        if (e.consecutiveFailures == MAX_CONSECUTIVE_FAILURES) {
            return e.isCancelled();
        }
        int strikes = ++e.consecutiveFailures;
        FailureLimiter limiter = e.failureLimiter;
        if (limiter == null) {
            limiter = new FailureLimiter("Sandpaper job '" + e.spec.label()
                    + "' on lane " + e.spec.lane());
            e.failureLimiter = limiter;
        }
        long verdict = limiter.admit(sampleClock());
        if (strikes < MAX_CONSECUTIVE_FAILURES) {
            String line = "Sandpaper job '" + e.spec.label() + "' threw on lane "
                    + e.spec.lane() + "; the rest of the pump carries on";
            if (verdict == 0L) {
                logError(line, crashed);
            } else if (verdict > 0L) {
                logError(limiter.key() + ": " + verdict + " more in the last 60 s; latest: "
                        + line, crashed);
            }
            return false;
        }
        if (e.neverDrop) {
            if (verdict >= 0L) {
                String line = "Sandpaper job '" + e.spec.label() + "' threw " + strikes
                        + " times on lane " + e.spec.lane()
                        + ". Kept; one line a minute until it runs clean";
                logError(verdict == 0L ? line
                        : limiter.key() + ": " + verdict + " more in the last 60 s; latest: " + line,
                        crashed);
            }
            return false;
        }
        e.cancel();
        logError("Sandpaper job '" + e.spec.label() + "' threw " + strikes
                + " times on lane " + e.spec.lane() + " and has been dropped", crashed);
        return true;
    }
    private static final int MAX_CONSECUTIVE_FAILURES = 3;
    // Saturating addition; pins at long ends, does not wrap.
    static long plus(long a, long b) {
        long sum = a + b;
        // Overflow when operands agree in sign and result disagrees.
        if (((a ^ sum) & (b ^ sum)) < 0) {
            return b < 0 ? Long.MIN_VALUE : Long.MAX_VALUE;
        }
        return sum;
    }
    // Spreads starvation deadline by a 1.0 to 1.5 scale factor.
    static long jitteredStarvationNanos(long declaredNanos, int sequenceIndex) {
        return (long) (declaredNanos * (1.0 + Stagger.radicalInverseBase2(sequenceIndex) * 0.5));
    }
    private static Tick tickFor(Entry e, long now, long pumpCount, long remainingNanos) {
        boolean first = firstAttempt(e);
        long since = elapsedNanos(e, now, first);
        long pumps = pumpsSince(e, pumpCount, first);
        long runIndex = e.cleanRuns;
        boolean catchUp = isCatchUp(e, first, since, pumps, runIndex);
        return new Tick(since, pumps, catchUp, remainingNanos, runIndex);
    }
    private static boolean firstAttempt(Entry e) {
        return e.lastRunPump == 0L;
    }
    private static long elapsedNanos(Entry e, long now, boolean first) {
        return first ? 0L : Math.max(0L, Math.max(0L, now - e.lastRunNanos) - e.pausedNanosSinceRun);
    }
    private static long pumpsSince(Entry e, long pumpCount, boolean first) {
        return first ? 0L : pumpCount - e.lastRunPump;
    }
    private static boolean isCatchUp(Entry e, boolean first, long since, long pumps, long runIndex) {
        boolean behind = e.timeBased ? (since > e.lateAfterNanos) : (pumps > e.periodPumps);
        return !first && behind && (runIndex != 0L);
    }
    // Lifetime totals; nothing resets them.
    public record LaneStats(long pumps, long ran, long deferred, int periodic, int sliced,
                           long freeChunks, long callbackNanos) {
    }
    public LaneStats stats(Lane lane) {
        stateLock.lock();
        try {
            LaneState state = lanes[lane.ordinal()];
            return new LaneStats(state.pumpCount, state.ran, state.deferred, state.periodic.size(),
                    state.slicedCount(), state.freeChunks, state.callbackNanos);
        } finally {
            stateLock.unlock();
        }
    }

    @FunctionalInterface
    public interface LaneStatsSink {
        void accept(long pumps, long ran, long deferred, int periodic, int sliced,
                    long freeChunks, long callbackNanos);
    }

    public void readStats(Lane lane, LaneStatsSink sink) {
        long pumps;
        long ran;
        long deferred;
        int periodic;
        int sliced;
        long freeChunks;
        long callbackNanos;
        stateLock.lock();
        try {
            LaneState state = lanes[lane.ordinal()];
            pumps = state.pumpCount;
            ran = state.ran;
            deferred = state.deferred;
            periodic = state.periodic.size();
            sliced = state.slicedCount();
            freeChunks = state.freeChunks;
            callbackNanos = state.callbackNanos;
        } finally {
            stateLock.unlock();
        }
        sink.accept(pumps, ran, deferred, periodic, sliced, freeChunks, callbackNanos);
    }

    public long tickValuesEngaged() {
        return tickValuesEngaged;
    }

    public long frameSpreadEngaged() {
        stateLock.lock();
        try {
            return checkSpreadOwner("Scheduler.frameSpreadEngaged") ? frameSpreadEngaged : 0L;
        } finally {
            stateLock.unlock();
        }
    }

    public long frameSpreadLate() {
        stateLock.lock();
        try {
            return checkSpreadOwner("Scheduler.frameSpreadLate") ? frameSpreadLate : 0L;
        } finally {
            stateLock.unlock();
        }
    }

    public long frameSpreadCompletedParts() {
        stateLock.lock();
        try {
            return checkSpreadOwner("Scheduler.frameSpreadCompletedParts") ? frameSpreadCompletedParts : 0L;
        } finally {
            stateLock.unlock();
        }
    }

    private static final long COST_REPORT_PERIOD_NANOS = 5_000_000_000L;
    private static final int MAX_COST_ROWS_PER_LANE = 64;
    private void reportCostsIfDue(Lane lane, LaneState state) {
        if (!CoreLog.isVerbose()) {
            return;
        }
        long now = sampleClock();
        if (state.costReportArmed && now - state.nextCostReportNanos < 0L) {
            return;
        }
        state.costReportArmed = true;
        state.nextCostReportNanos = now + COST_REPORT_PERIOD_NANOS;
        logVerbose(String.format(Locale.ROOT,
                "%s cost table: pump %d, %d periodic, %d sliced; lane totals ran %d,"
                        + " deferred %d, free chunks %d",
                lane, state.pumpCount, state.periodic.size(), state.slicedCount(),
                state.ran, state.deferred, state.freeChunks));
        int shown = reportCostRows(lane, state.periodic, false, 0);
        shown = reportCostRows(lane, state.sliced, true, shown);
        for (SpreadEntry e = state.parkedHead; e != null && shown < MAX_COST_ROWS_PER_LANE; ) {
            SpreadEntry next = e.parkedNext;
            reportCostRow(lane, e, "sliced");
            shown++;
            e = next;
        }
        int entries = state.periodic.size() + state.slicedCount();
        if (shown < entries) {
            logVerbose(String.format(Locale.ROOT,
                    "%s cost table: %d further job(s) not listed; this table stops at %d"
                            + " rows a lane.",
                    lane, entries - shown, MAX_COST_ROWS_PER_LANE));
        }
    }
    private int reportCostRows(Lane lane, ArrayList<Entry> entries, boolean sliced,
                                      int shown) {
        String kind = sliced ? "sliced" : "periodic";
        for (int i = 0; i < entries.size() && shown < MAX_COST_ROWS_PER_LANE; i++) {
            Entry e = entries.get(i);
            if (e != null) {
                reportCostRow(lane, e, kind);
                shown++;
            }
        }
        return shown;
    }

    private void reportCostRow(Lane lane, Entry e, String kind) {
        logVerbose(String.format(Locale.ROOT,
                "%s #%d %s (%s) runs %d avg %dus peak %dus%s def %d over %d%s",
                lane, e.index, e.costName, kind, e.runs,
                e.costEmaNanos / 1_000L, e.peakCostNanos / 1_000L,
                e.costDeadline,
                e.deferrals, e.overruns, conditionOf(e)));
    }
    private static String nameOf(JobSpec spec) {
        return spec.owner().isEmpty() ? spec.label() : spec.owner() + "/" + spec.label();
    }
    private static String deadlineOf(JobSpec spec, boolean sliced, boolean mustRun) {
        if (sliced || mustRun) {
            return "";
        }
        return spec.hasDeadline()
                ? " dl " + (spec.deadlineNanos() / 1_000_000L) + "ms"
                : " dl NONE";
    }
    private static String conditionOf(Entry e) {
        if (e.isCancelled()) {
            return " CANCELLED";
        }
        if (e.isPaused()) {
            return " PAUSED";
        }
        return e instanceof SpreadEntry spread && !spread.active() ? " DORMANT" : "";
    }
    private static final class DueNode {
        final Entry entry;
        long version;
        long at;
        long epoch;
        boolean queued;

        DueNode(Entry entry) {
            this.entry = entry;
        }
    }

    // Same sift order as java.util.PriorityQueue.
    private static final class DueHeap {
        private DueNode[] nodes = new DueNode[16];
        private int size;

        boolean isEmpty() {
            return size == 0;
        }

        DueNode peek() {
            return nodes[0];
        }

        void add(DueNode node) {
            if (size == nodes.length) {
                nodes = Arrays.copyOf(nodes, size * 2);
            }
            int at = size++;
            while (at > 0) {
                int parent = (at - 1) >>> 1;
                if (compare(node, nodes[parent]) >= 0) {
                    break;
                }
                nodes[at] = nodes[parent];
                at = parent;
            }
            nodes[at] = node;
        }

        // Removes top node; caller checks isEmpty first.
        DueNode remove() {
            DueNode top = nodes[0];
            DueNode last = nodes[--size];
            nodes[size] = null;
            if (size > 0) {
                siftDown(0, last);
            }
            return top;
        }

        void removeStale() {
            int kept = 0;
            for (int i = 0; i < size; i++) {
                DueNode node = nodes[i];
                if (node.version == node.entry.dueVersion) {
                    nodes[kept++] = node;
                }
            }
            if (kept == size) {
                return;
            }
            Arrays.fill(nodes, kept, size, null);
            size = kept;
            for (int i = (kept >>> 1) - 1; i >= 0; i--) {
                siftDown(i, nodes[i]);
            }
        }

        private void siftDown(int at, DueNode node) {
            int half = size >>> 1;
            while (at < half) {
                int child = (at << 1) + 1;
                if (child + 1 < size && compare(nodes[child], nodes[child + 1]) > 0) {
                    child++;
                }
                if (compare(node, nodes[child]) <= 0) {
                    break;
                }
                nodes[at] = nodes[child];
                at = child;
            }
            nodes[at] = node;
        }

        private static int compare(DueNode a, DueNode b) {
            int byEpoch = Long.compare(a.epoch, b.epoch);
            return byEpoch != 0 ? byEpoch : Long.compareUnsigned(a.at, b.at);
        }
    }

    // Min-heap ordered by lowest registration index first.
    private static final class IndexHeap {
        private Entry[] entries = new Entry[16];
        private int size;

        boolean isEmpty() {
            return size == 0;
        }

        void add(Entry entry) {
            if (size == entries.length) {
                entries = Arrays.copyOf(entries, size * 2);
            }
            int at = size++;
            while (at > 0) {
                int parent = (at - 1) >>> 1;
                if (entry.index >= entries[parent].index) {
                    break;
                }
                entries[at] = entries[parent];
                at = parent;
            }
            entries[at] = entry;
        }

        // Removes top node; caller checks isEmpty first.
        Entry remove() {
            Entry top = entries[0];
            Entry last = entries[--size];
            entries[size] = null;
            int at = 0;
            int half = size >>> 1;
            while (at < half) {
                int child = (at << 1) + 1;
                if (child + 1 < size && entries[child].index > entries[child + 1].index) {
                    child++;
                }
                if (last.index <= entries[child].index) {
                    break;
                }
                entries[at] = entries[child];
                at = child;
            }
            if (size > 0) {
                entries[at] = last;
            }
            return top;
        }

        void clear() {
            Arrays.fill(entries, 0, size, null);
            size = 0;
        }
    }

    private static final class LaneState {
        final ArrayList<Entry> periodic = new ArrayList<>(16);
        final ArrayList<Entry> sliced = new ArrayList<>(16);
        final ArrayList<Entry> deferrable = new ArrayList<>(16);
        final ArrayList<Entry> collected = new ArrayList<>(16);
        final ArrayList<Entry> pendingPeriodic = new ArrayList<>(16);
        final IndexHeap mustRunReady = new IndexHeap();
        final DueHeap pumpDue = new DueHeap();
        final DueHeap timeDue = new DueHeap();
        Entry changedHead;
        int staleDue;
        long anchorNanos;
        long anchorEpoch;
        boolean anchorSet;
        final Map<Long, long[]> nextPhase = new HashMap<>();
        final Map<Long, long[]> nextTimePhase = new HashMap<>();
        boolean pumping;
        boolean spreadPump;
        // Thread inside this lane pump.
        Thread pumpingThread;
        long pumpCount;
        long ran;
        long callbackNanos;
        long deferred;
        long freeChunks;
        int slicedCursor;
        int listedSpread;
        SpreadEntry spreadHead;
        SpreadEntry spreadTail;
        int slicedTombstones;
        boolean slicedNeedsCompaction;
        int parkedSpread;
        SpreadEntry parkedHead;
        SpreadEntry parkedTail;
        SpreadEntry deadlineHead;
        SpreadEntry deadlineTail;
        SpreadEntry debtHead;
        SpreadEntry debtTail;
        boolean spreadFreeTurn;
        int deadlined;
        volatile long slicedWakeNanos = Long.MIN_VALUE;
        private volatile boolean slicedRescan = true;
        boolean slicedWakeNanosArmed;
        // Cancellation counter guarded by scheduler stateLock.
        int cancellations;
        long nextCostReportNanos;
        boolean costReportArmed;
        final Scheduler owner;
        LaneState(Scheduler owner) {
            this.owner = owner;
        }
        void queueChange(Entry entry) {
            if (!entry.sliced && !entry.queuedChange) {
                entry.queuedChange = true;
                entry.changedNext = changedHead;
                changedHead = entry;
            }
        }

        void invalidate(Entry entry) {
            entry.dueVersion++;
            if (entry.dueNode != null && entry.dueNode.queued) {
                staleDue++;
                entry.dueNode = null;
            }
        }

        void schedule(Entry entry) {
            DueNode node = entry.dueNode;
            if (node == null) {
                node = new DueNode(entry);
                entry.dueNode = node;
            }
            node.version = entry.dueVersion;
            node.at = entry.timeBased ? entry.nextDueNanos : entry.nextDuePump;
            node.epoch = entry.timeBased ? epochOf(node.at) : 0L;
            node.queued = true;
            (entry.timeBased ? timeDue : pumpDue).add(node);
        }

        void observeTime(long now) {
            if (!anchorSet) {
                anchorSet = true;
                anchorNanos = now;
            } else if (now - anchorNanos >= 0L) {
                if (Long.compareUnsigned(now, anchorNanos) < 0) {
                    anchorEpoch++;
                }
                anchorNanos = now;
            }
        }

        // Samples are less than half a clock cycle apart.
        long epochOf(long nanos) {
            int rawOrder = Long.compareUnsigned(nanos, anchorNanos);
            if (nanos - anchorNanos >= 0L && rawOrder < 0) {
                return anchorEpoch + 1L;
            }
            if (nanos - anchorNanos < 0L && rawOrder > 0) {
                return anchorEpoch - 1L;
            }
            return anchorEpoch;
        }

        void resetSlicedWake() {
            slicedWakeNanos = Long.MIN_VALUE;
            slicedRescan = true;
        }

        boolean consumeSlicedRescan() {
            if (!slicedRescan) {
                return false;
            }
            slicedRescan = false;
            return true;
        }

        int slicedCount() {
            return sliced.size() - slicedTombstones + parkedSpread;
        }

        void reserveSlicedCapacity(int extra) {
            long needed = (long) slicedCount() + listedSpread + parkedSpread + extra;
            if (needed > Integer.MAX_VALUE) {
                throw new OutOfMemoryError("Too many sliced handles");
            }
            sliced.ensureCapacity((int) needed);
        }

        void appendSpread(SpreadEntry e) {
            e.slicedIndex = sliced.size();
            sliced.add(e);
            e.spreadPrev = spreadTail;
            if (spreadTail == null) {
                spreadHead = e;
            } else {
                spreadTail.spreadNext = e;
            }
            spreadTail = e;
            listedSpread++;
        }

        void unlinkListedSpread(SpreadEntry e) {
            SpreadEntry previous = e.spreadPrev;
            SpreadEntry next = e.spreadNext;
            if (previous == null) {
                spreadHead = next;
            } else {
                previous.spreadNext = next;
            }
            if (next == null) {
                spreadTail = previous;
            } else {
                next.spreadPrev = previous;
            }
            e.spreadPrev = null;
            e.spreadNext = null;
            listedSpread--;
        }

        void parkSpread(SpreadEntry e) {
            e.slicedIndex = -1;
            unlinkListedSpread(e);
            e.parked = true;
            e.parkedPrev = parkedTail;
            if (parkedTail == null) {
                parkedHead = e;
            } else {
                parkedTail.parkedNext = e;
            }
            parkedTail = e;
            parkedSpread++;
        }

        void unlinkParked(SpreadEntry e) {
            SpreadEntry previous = e.parkedPrev;
            SpreadEntry next = e.parkedNext;
            if (previous == null) {
                parkedHead = next;
            } else {
                previous.parkedNext = next;
            }
            if (next == null) {
                parkedTail = previous;
            } else {
                next.parkedPrev = previous;
            }
            e.parkedPrev = null;
            e.parkedNext = null;
            e.parked = false;
            parkedSpread--;
        }

        void relinkSpread(SpreadEntry e) {
            if (e.parked) {
                unlinkParked(e);
            } else {
                sliced.set(e.slicedIndex, null);
                slicedTombstones++;
                unlinkListedSpread(e);
            }
            appendSpread(e);
        }

        void appendDebt(SpreadEntry e) {
            e.debtPrev = debtTail;
            if (debtTail == null) {
                debtHead = e;
            } else {
                debtTail.debtNext = e;
            }
            debtTail = e;
        }

        void unlinkDebt(SpreadEntry e) {
            SpreadEntry prev = e.debtPrev;
            SpreadEntry next = e.debtNext;
            if (prev == null) {
                if (debtHead != e) {
                    return;
                }
                debtHead = next;
            } else {
                prev.debtNext = next;
            }
            if (next == null) {
                debtTail = prev;
            } else {
                next.debtPrev = prev;
            }
            e.debtPrev = null;
            e.debtNext = null;
        }

        long claimPhase(long periodPumps, long firstPump) {
            return claimPhase(nextPhase, periodPumps, firstPump);
        }
        int claimTimePhase(long periodNanos) {
            return (int) claimPhase(nextTimePhase, periodNanos, 0L);
        }
        private static long claimPhase(Map<Long, long[]> phases, Long period, long first) {
            long[] phase = phases.get(period);
            if (phase == null) {
                phase = new long[] { first, 0L };
                phases.put(period, phase);
            }
            phase[1]++;
            return phase[0]++;
        }
        void releasePhase(JobSpec spec) {
            Map<Long, long[]> phases = spec.timeBased() ? nextTimePhase : nextPhase;
            Long period = spec.timeBased() ? spec.periodNanos() : spec.periodPumps();
            long[] phase = phases.get(period);
            if (--phase[1] == 0L) {
                phases.remove(period);
            }
        }
    }
    private static final class SpreadEntry extends Entry implements FrameSpreadHandle {
        final int parts;
        final int maxPumps;
        // Holds the running remainder when parts fit maxPumps.
        int phase;
        volatile FramePart work;
        int nextPart;
        int eligiblePumps;
        int target;
        boolean ready;
        boolean late;
        boolean dormant;
        int slicedIndex;
        SpreadEntry spreadPrev;
        SpreadEntry spreadNext;
        boolean parked;
        SpreadEntry parkedPrev;
        SpreadEntry parkedNext;
        boolean inCallback;
        SpreadEntry deadlineNext;
        SpreadEntry debtPrev;
        SpreadEntry debtNext;

        SpreadEntry(JobSpec spec, int index, LaneState lane, int parts, int maxPumps,
                    FramePart work, long now) {
            super(spec, index, lane, true);
            this.parts = parts;
            this.maxPumps = maxPumps;
            this.phase = Math.floorMod(index, maxPumps);
            this.work = work;
            registeredAtNanos = now;
        }

        boolean active() {
            return !dormant;
        }

        boolean readyForBudget() {
            return ready && active() && nextPart < target;
        }

        @Override
        public boolean rearm() {
            Scheduler owner = lane.owner;
            owner.stateLock.lock();
            try {
                owner.checkSpreadOwner("FrameSpreadHandle.rearm");
                if (active() || inCallback || isCancelled()) {
                    return false;
                }
                lane.relinkSpread(this);
                nextPart = 0;
                eligiblePumps = 0;
                target = 0;
                phase = Math.floorMod(index, maxPumps);
                ready = false;
                late = false;
                dormant = false;
                return true;
            } finally {
                owner.stateLock.unlock();
            }
        }

        @Override
        public boolean isLate() {
            Scheduler owner = lane.owner;
            owner.stateLock.lock();
            try {
                owner.checkSpreadOwner("FrameSpreadHandle.isLate");
                return late;
            } finally {
                owner.stateLock.unlock();
            }
        }
    }

    private static class Entry implements Handle {
        final JobSpec spec;
        final int index;
        final LaneState lane;
        volatile Job job;
        volatile SlicedJob slicedJob;
        volatile ValuesJob valuesJob;
        volatile ValuesStep valuesStep;
        final boolean sliced;
        private static final int CANCELLED = 1;
        private static final int PAUSED = 1 << 1;
        private static final int RESUMED = 1 << 2;
        private static final int EXPEDITED = 1 << 3;
        private static final int RETIME = 1 << 4;
        private static final VarHandle COST_EMA = longField(Entry.class, "costEmaNanos");
        private static final VarHandle DEFERRALS = longField(Entry.class, "deferrals");
        private static final VarHandle RUNS = longField(Entry.class, "runs");
        private static final VarHandle PEAK_COST = longField(Entry.class, "peakCostNanos");
        private static final VarHandle OVERRUNS = longField(Entry.class, "overruns");
        // Request flags written only under stateLock.
        private volatile int requests;
        private long wantedPeriod;
        private long retimeAtNanos;
        Entry changedNext;
        boolean queuedChange;
        boolean indexed;
        long collectedPump;
        long dueVersion;
        DueNode dueNode;
        boolean released;
        final boolean timeBased;
        final boolean mustRun;
        final boolean neverDrop;
        final int priorityWeight;
        // Pump on which this job last yielded.
        long yieldedOnPump = -1L;
        volatile long periodPumps;
        volatile long periodNanos;
        // Starvation threshold derived from periodNanos.
        volatile long lateAfterNanos;
        long registeredAtNanos;
        long nextDuePump;
        long nextDueNanos;
        boolean due;
        long dueSinceNanos;
        private long pausedAtNanos;
        long pendingPausedNanos;
        long pausedNanosSinceRun;
        long lastRunNanos;
        long lastRunPump;
        long lastCleanRunNanos;
        volatile long costEmaNanos;
        volatile long deferrals;
        volatile long runs;
        long cleanRuns;
        volatile long peakCostNanos;
        volatile long overruns;
        int consecutiveFailures;
        FailureLimiter failureLimiter;
        int consecutiveEscalationOverruns;
        long failedOnPump;
        long pauseEpoch;
        boolean resumedSinceRun;
        final long starvationDeadlineNanos;
        private final String costName;
        private final String costDeadline;
        Entry(JobSpec spec, int index, LaneState lane, boolean sliced) {
            this.spec = spec;
            this.index = index;
            this.lane = lane;
            this.sliced = sliced;
            this.timeBased = spec.timeBased();
            this.mustRun = spec.isMustRun();
            this.neverDrop = spec.isNeverDropped();
            this.priorityWeight = spec.priority().weight();
            this.periodPumps = spec.periodPumps();
            this.periodNanos = spec.periodNanos();
            this.lateAfterNanos = plus(this.periodNanos, this.periodNanos / 2L);
            this.starvationDeadlineNanos =
                    jitteredStarvationNanos(spec.starvationNanos(), index);
            this.costName = nameOf(spec);
            this.costDeadline = deadlineOf(spec, sliced, mustRun);
        }
        boolean starved(long now) {
            return due && (now - dueSinceNanos) >= starvationDeadlineNanos;
        }
        void recordCleanRun(long at) {
            consecutiveFailures = 0;
            cleanRuns++;
            lastCleanRunNanos = at;
        }
        void recordCost(long nanos, long given) {
            if (nanos > 0L) {
                long mean = costEmaNanos;
                COST_EMA.setRelease(this, mean == 0L ? nanos : (mean * 3 + nanos) >>> 2);
            }
            RUNS.setRelease(this, runs + 1L);
            if (nanos > peakCostNanos) {
                PEAK_COST.setRelease(this, nanos);
            }
            if (given > 0L && nanos > given) {
                OVERRUNS.setRelease(this, overruns + 1L);
            }
        }
        @Override
        public String label() {
            return spec.label();
        }
        boolean hasRequest(int mask) {
            return (requests & mask) != 0;
        }

        private void setRequest(int mask) {
            requests = requests | mask;
        }

        private void clearRequest(int mask) {
            requests = requests & ~mask;
        }

        @Override
        public boolean isCancelled() {
            return hasRequest(CANCELLED);
        }

        @Override
        public void cancel() {
            ReentrantLock lock = lane.owner.stateLock;
            lock.lock();
            try {
                cancelLocked();
            } finally {
                lock.unlock();
            }
        }

        boolean cancelLocked() {
            if (isCancelled()) {
                return false;
            }
            job = null;
            slicedJob = null;
            valuesJob = null;
            valuesStep = null;
            if (this instanceof SpreadEntry spread) {
                spread.work = null;
            }
            setRequest(CANCELLED);
            lane.queueChange(this);
            lane.cancellations++;
            return true;
        }

        @Override
        public void setPaused(boolean pause) {
            Scheduler owner = lane.owner;
            owner.stateLock.lock();
            try {
                if (isPaused() == pause || isCancelled()) {
                    return;
                }
                long sampled = owner.sampleClock();
                if (isPaused() == pause || isCancelled()) {
                    return;
                }
                if (pause) {
                    pausedAtNanos = lastRunPump != 0L && lastRunNanos - sampled > 0L ? lastRunNanos : sampled;
                    setRequest(PAUSED);
                    lane.queueChange(this);
                    return;
                }
                long start = lastRunPump != 0L && lastRunNanos - pausedAtNanos > 0L
                        ? lastRunNanos : pausedAtNanos;
                pendingPausedNanos = plus(pendingPausedNanos, Math.max(0L, sampled - start));
                pauseEpoch++;
                requests = (requests | RESUMED) & ~PAUSED;
                lane.queueChange(this);
                lane.resetSlicedWake();
            } finally {
                owner.stateLock.unlock();
            }
        }

        void markRunStarted(long now, long pumpCount) {
            lastRunNanos = now;
            lastRunPump = pumpCount;
            pausedNanosSinceRun = 0L;
            resumedSinceRun = false;
        }
        boolean tollPause() {
            if (isPaused()) {
                return false;
            }
            if (hasRequest(RESUMED)) {
                if (due) {
                    dueSinceNanos += pendingPausedNanos;
                }
                pausedNanosSinceRun = plus(pausedNanosSinceRun, pendingPausedNanos);
                pendingPausedNanos = 0L;
                clearRequest(RESUMED);
                resumedSinceRun = true;
            }
            return true;
        }

        @Override
        public boolean isPaused() {
            return hasRequest(PAUSED);
        }

        @Override
        public void expedite() {
            if (sliced) {
                throw new IllegalStateException("Job '" + spec.label() + "' was registered"
                        + " through Scheduler.registerSliced. expedite has no effect on a"
                        + " sliced job."
                        + " Use Scheduler.register instead.");
            }
            ReentrantLock lock = lane.owner.stateLock;
            lock.lock();
            try {
                if (!isCancelled() && !isPaused()) {
                    setRequest(EXPEDITED);
                    lane.queueChange(this);
                }
            } finally {
                lock.unlock();
            }
        }

        @Override
        public long averageCostNanos() {
            return costEmaNanos;
        }
        @Override
        public long deferrals() {
            return deferrals;
        }
        @Override
        public long runs() {
            return runs;
        }
        @Override
        public long peakCostNanos() {
            return peakCostNanos;
        }
        @Override
        public long overruns() {
            return overruns;
        }
        @Override
        public void setPeriodMillis(long millis) {
            lane.owner.stateLock.lock();
            try {
                if (millis < 1) {
                    throw new IllegalArgumentException("millis must be >= 1, was " + millis);
                }
                if (!spec.timeBased()) {
                    throw new IllegalStateException("Job '" + spec.label() + "' counts pumps,"
                            + " not time. Use setPeriodPumps or"
                            + " JobSpec.everyMillis.");
                }
                long wanted = JobSpec.nanos(millis, "millis");
                if (spec.hasDeadline() && wanted >= spec.deadlineNanos()) {
                    wanted = spec.deadlineNanos() - 1L;
                }
                if (wanted != requestedPeriod()) {
                    retimeAtNanos = lane.owner.sampleClock();
                    requestRetime(wanted);
                }
            } finally {
                lane.owner.stateLock.unlock();
            }
        }
        @Override
        public void setPeriodPumps(long pumps) {
            lane.owner.stateLock.lock();
            try {
                if (pumps < 1) {
                    throw new IllegalArgumentException("pumps must be >= 1, was " + pumps);
                }
                if (spec.timeBased()) {
                    throw new IllegalStateException("Job '" + spec.label() + "' counts time,"
                            + " not pumps. Use setPeriodMillis or"
                            + " JobSpec.everyPumps.");
                }
                if (pumps == requestedPeriod()) {
                    return;
                }
                if (spec.hasDeadline()) {
                    throw new IllegalStateException("Job '" + spec.label() + "' declared a"
                            + " deadline of " + (spec.deadlineNanos() / 1_000_000L) + " ms and"
                            + " counts pumps. Refused."
                            + " Register it without"
                            + " withDeadlineMillis.");
                }
                requestRetime(pumps);
            } finally {
                lane.owner.stateLock.unlock();
            }
        }
        private long requestedPeriod() {
            if (hasRequest(RETIME)) {
                return wantedPeriod;
            }
            return timeBased ? periodNanos : periodPumps;
        }

        private void requestRetime(long period) {
            wantedPeriod = period;
            setRequest(RETIME);
            lane.queueChange(this);
        }

        private void applyRetime() {
            if (!hasRequest(RETIME)) {
                return;
            }
            clearRequest(RETIME);
            if (timeBased) {
                periodNanos = wantedPeriod;
                lateAfterNanos = plus(periodNanos, periodNanos / 2L);
                rearmNanos(periodNanos, retimeAtNanos);
            } else {
                periodPumps = wantedPeriod;
                rearmPumps(periodPumps);
            }
        }

        private void rearmNanos(long period, long now) {
            long armed = lastRunPump == 0L ? nextDueNanos : lastRunNanos + period;
            nextDueNanos = armed - now <= period ? armed : now + period;
            standDownIfDeferred(now - nextDueNanos < 0L);
        }
        private void rearmPumps(long period) {
            long seen = lane.pumpCount;
            long armed = lastRunPump == 0L ? nextDuePump : plus(lastRunPump, period);
            nextDuePump = Math.min(armed, plus(seen, period));
            standDownIfDeferred(nextDuePump > seen);
        }
        private void standDownIfDeferred(boolean deferred) {
            if (due && deferred) {
                due = false;
                dueSinceNanos = 0L;
            }
        }
        @Override
        public long periodMillis() {
            return timeBased ? readRequestedPeriod() / 1_000_000L : 0L;
        }
        @Override
        public long periodPumps() {
            return timeBased ? 0L : readRequestedPeriod();
        }

        private long readRequestedPeriod() {
            ReentrantLock lock = lane.owner.stateLock;
            lock.lock();
            try {
                return requestedPeriod();
            } finally {
                lock.unlock();
            }
        }

        @Override
        public int registrationIndex() {
            return index;
        }
    }
}
