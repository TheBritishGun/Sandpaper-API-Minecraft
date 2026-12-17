package dev.sandpaper.core;

import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Predicate;

// One lock guards every lane and the shared size.
final class WorkPoolPriorityQueue {
    interface Entry extends Runnable {
        Priority priority();
    }

    private static final int HIGH = 0;
    private static final int NORMAL = 1;
    private static final int LOW = 2;
    private static final int PROMOTE_AFTER = 8;
    private static final int LOW_PROMOTE_AFTER = PROMOTE_AFTER * 2;

    private final ReentrantLock lock;
    private final Condition notEmpty;
    private static final int EMPTY = -1;
    private static final int LANES = 3;

    private final Runnable[] tasks;
    private final int[] next;
    private final int[] heads = new int[LANES];
    private final int[] tails = new int[LANES];
    private int unused;
    private int free = EMPTY;
    private final int capacity;
    private int size;
    private int highTakes;
    private int lowWait;
    private volatile boolean closed;

    WorkPoolPriorityQueue(int capacity) {
        this(capacity, new ReentrantLock());
    }

    WorkPoolPriorityQueue(int capacity, ReentrantLock lock) {
        if (capacity < 1) {
            throw new IllegalArgumentException("queue capacity must be positive");
        }
        this.capacity = capacity;
        this.lock = lock;
        notEmpty = lock.newCondition();
        tasks = new Runnable[capacity];
        next = new int[capacity];
        Arrays.fill(heads, EMPTY);
        Arrays.fill(tails, EMPTY);
    }

    int capacity() {
        return capacity;
    }

    boolean offer(Runnable task) {
        lock.lock();
        try {
            return offerLocked(task);
        } finally {
            lock.unlock();
        }
    }

    boolean offerLocked(Runnable task) {
        Objects.requireNonNull(task, "task");
        int lane = laneOf(task);
        if (closed || size >= capacity) {
            return false;
        }
        int slot;
        if (free == EMPTY) {
            slot = unused++;
        } else {
            slot = free;
            free = next[slot];
        }
        tasks[slot] = task;
        next[slot] = EMPTY;
        int tail = tails[lane];
        if (tail == EMPTY) {
            heads[lane] = slot;
        } else {
            next[tail] = slot;
        }
        tails[lane] = slot;
        size++;
        notEmpty.signal();
        return true;
    }

    Runnable poll() {
        lock.lock();
        try {
            return pollLocked();
        } finally {
            lock.unlock();
        }
    }

    Runnable pollLocked() {
        return size == 0 ? null : takeFirst();
    }

    void awaitLocked() throws InterruptedException {
        notEmpty.await();
    }

    // Absolute deadline in System.nanoTime units.
    Runnable takeUntil(long deadlineNanos) throws InterruptedException {
        lock.lockInterruptibly();
        try {
            while (size == 0) {
                if (closed) {
                    return null;
                }
                long left = deadlineNanos - System.nanoTime();
                if (left <= 0L) {
                    return null;
                }
                notEmpty.awaitNanos(left);
            }
            return takeFirst();
        } finally {
            lock.unlock();
        }
    }

    // Wakes every waiter; later takes return at once.
    void close() {
        lock.lock();
        try {
            closeLocked();
        } finally {
            lock.unlock();
        }
    }

    void closeLocked() {
        closed = true;
        notEmpty.signalAll();
    }

    private Runnable takeFirst() {
        int lane = choose();
        int slot = heads[lane];
        Runnable task = tasks[slot];
        unlink(lane, EMPTY, slot, next[slot]);
        if (lane == HIGH) {
            highTakes = lowerWaiting() ? Math.min(highTakes + 1, PROMOTE_AFTER) : 0;
        } else if (lane == NORMAL || heads[NORMAL] == EMPTY) {
            highTakes = 0;
        }
        if (lane != LOW && heads[LOW] != EMPTY) {
            lowWait = Math.min(lowWait + 1, LOW_PROMOTE_AFTER);
        } else {
            lowWait = 0;
        }
        return task;
    }

    private boolean lowerWaiting() {
        return heads[NORMAL] != EMPTY || heads[LOW] != EMPTY;
    }

    private int choose() {
        if (lowWait == LOW_PROMOTE_AFTER && heads[LOW] != EMPTY) {
            return LOW;
        }
        int lowerLane = heads[NORMAL] != EMPTY ? NORMAL : LOW;
        if (heads[HIGH] == EMPTY) {
            return lowerLane;
        }
        if (highTakes == PROMOTE_AFTER && heads[lowerLane] != EMPTY) {
            return lowerLane;
        }
        return HIGH;
    }

    // Returns true when at least one queued task matched.
    boolean removeIf(Predicate<Runnable> filter) {
        Objects.requireNonNull(filter, "filter");
        lock.lock();
        try {
            int before = size;
            for (int lane = 0; lane < LANES; lane++) {
                int previous = EMPTY;
                for (int slot = heads[lane]; slot != EMPTY; ) {
                    int following = next[slot];
                    if (filter.test(tasks[slot])) {
                        unlink(lane, previous, slot, following);
                    } else {
                        previous = slot;
                    }
                    slot = following;
                }
            }
            if (!lowerWaiting()) {
                highTakes = 0;
            }
            if (heads[LOW] == EMPTY) {
                lowWait = 0;
            }
            return size != before;
        } finally {
            lock.unlock();
        }
    }

    int size() {
        lock.lock();
        try {
            return sizeLocked();
        } finally {
            lock.unlock();
        }
    }

    int sizeLocked() {
        return size;
    }

    private static int laneOf(Runnable task) {
        Priority priority = task instanceof Entry entry ? entry.priority() : Priority.NORMAL;
        if (priority == Priority.HIGH) return HIGH;
        if (priority == Priority.NORMAL) return NORMAL;
        if (priority == Priority.LOW) return LOW;
        throw new NullPointerException();
    }

    private void unlink(int lane, int previous, int slot, int following) {
        if (previous == EMPTY) {
            heads[lane] = following;
        } else {
            next[previous] = following;
        }
        if (following == EMPTY) {
            tails[lane] = previous;
        }
        tasks[slot] = null;
        next[slot] = free;
        free = slot;
        size--;
    }
}
