package dev.sandpaper.nativecore;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SegmentAllocator;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;

// One Arena with a hard byte ceiling and exact accounting.
public final class BoundedArena implements SegmentAllocator, AutoCloseable {
    // State word: closed bit, closing bit, admitted count.
    private static final long CLOSED_BIT = Long.MIN_VALUE;
    private static final long CLOSING_BIT = Long.MIN_VALUE >>> 1;
    private static final long ADMISSION_MASK = CLOSING_BIT - 1L;
    private static final int MAX_SPINS = 64;
    private static final long PARK_NANOS = 100_000L;

    private final Arena arena;
    private final Thread owner;
    private final long maxBytes;
    private final AtomicLong usedBytes = new AtomicLong();
    private final AtomicLong state = new AtomicLong();

    private BoundedArena(Arena arena, Thread owner, long maxBytes) {
        this.arena = arena;
        this.owner = owner;
        this.maxBytes = maxBytes;
    }

    public static BoundedArena confined(long maxBytes) {
        long cap = requireCap(maxBytes);
        return new BoundedArena(Arena.ofConfined(), Thread.currentThread(), cap);
    }

    public static BoundedArena shared(long maxBytes) {
        long cap = requireCap(maxBytes);
        return new BoundedArena(Arena.ofShared(), null, cap);
    }

    // Allocate one bounded segment at the given alignment.
    public MemorySegment allocate(long byteSize, long alignment) {
        if (byteSize < 0) {
            throw new IllegalArgumentException("byteSize must not be negative: " + byteSize);
        }
        if (alignment < 1L || (alignment & (alignment - 1L)) != 0L) {
            throw new IllegalArgumentException("alignment must be a power of two: " + alignment);
        }
        if (owner != null) {
            return allocateConfined(byteSize, alignment);
        }
        admit();
        try {
            reserve(byteSize);
            try {
                return arena.allocate(byteSize, alignment);
            } catch (Throwable thrown) {
                releaseBytes(byteSize);
                throw thrown;
            }
        } finally {
            releaseAdmission();
        }
    }

    // Allocate one bounded segment at eight byte alignment.
    public MemorySegment allocate(long byteSize) {
        return allocate(byteSize, 8L);
    }

    public MemorySegment allocateZeroed(long byteSize, long alignment) {
        return allocate(byteSize, alignment);
    }

    public long usedBytes() {
        return usedBytes.get();
    }

    // The bytes still available under the ceiling.
    public long remainingBytes() {
        return Math.max(0L, maxBytes - usedBytes.get());
    }

    // The ceiling this arena was built with.
    public long maxBytes() {
        return maxBytes;
    }

    // The underlying arena through the ceiling, refused after close.
    public Arena arena() {
        requireOpen();
        return new BoundedView(this, arena);
    }

    // A refused close leaves the arena open, bytes unchanged.
    @Override
    public void close() {
        if (!beginClose()) {
            return;
        }
        boolean closedNow = false;
        try {
            awaitQuiet();
            arena.close();
            state.set(CLOSED_BIT);
            usedBytes.set(0L);
            closedNow = true;
        } finally {
            if (!closedNow) {
                state.updateAndGet(value -> value & ~CLOSING_BIT);
            }
        }
    }

    @Override
    public String toString() {
        return "BoundedArena[used=" + usedBytes.get() + ", max=" + maxBytes + "]";
    }

    // Only the owner writes counters, so no CAS.
    private MemorySegment allocateConfined(long byteSize, long alignment) {
        boolean owned = Thread.currentThread() == owner;
        if (((owned ? state.getPlain() : state.get()) & CLOSED_BIT) != 0L) {
            throw new IllegalStateException("bounded arena is closed.");
        }
        long current = owned ? usedBytes.getPlain() : usedBytes.get();
        requireRoom(current, byteSize);
        if (!owned) {
            // Throws WrongThreadException and leaves the counters alone.
            return arena.allocate(byteSize, alignment);
        }
        usedBytes.setOpaque(current + byteSize);
        try {
            return arena.allocate(byteSize, alignment);
        } catch (Throwable thrown) {
            usedBytes.setOpaque(current);
            throw thrown;
        }
    }

    private void requireRoom(long current, long byteSize) {
        if (byteSize > maxBytes - current) {
            throw new IllegalStateException("bounded arena holds " + current + " of " + maxBytes
                    + " bytes, asked for " + byteSize);
        }
    }

    private void admit() {
        int spins = 0;
        while (true) {
            long value = state.get();
            if ((value & CLOSED_BIT) != 0L) {
                throw new IllegalStateException("bounded arena is closed.");
            }
            if ((value & CLOSING_BIT) != 0L) {
                if (spins < MAX_SPINS) {
                    spins++;
                    Thread.onSpinWait();
                } else {
                    LockSupport.parkNanos(PARK_NANOS);
                }
                continue;
            }
            if ((value & ADMISSION_MASK) == ADMISSION_MASK) {
                throw new IllegalStateException("bounded arena has too many concurrent allocations.");
            }
            if (state.compareAndSet(value, value + 1L)) {
                return;
            }
        }
    }

    private void releaseAdmission() {
        state.decrementAndGet();
    }

    private boolean beginClose() {
        int spins = 0;
        while (true) {
            long value = state.get();
            if ((value & CLOSED_BIT) != 0L) {
                return false;
            }
            if ((value & CLOSING_BIT) != 0L) {
                if (spins < MAX_SPINS) {
                    spins++;
                    Thread.onSpinWait();
                } else {
                    LockSupport.parkNanos(PARK_NANOS);
                }
                continue;
            }
            if (state.compareAndSet(value, value | CLOSING_BIT)) {
                return true;
            }
        }
    }

    private void awaitQuiet() {
        int spins = 0;
        while ((state.get() & ADMISSION_MASK) != 0L) {
            if (spins < MAX_SPINS) {
                spins++;
                Thread.onSpinWait();
            } else {
                LockSupport.parkNanos(PARK_NANOS);
            }
        }
    }

    private void reserve(long byteSize) {
        while (true) {
            long current = usedBytes.get();
            requireRoom(current, byteSize);
            if (usedBytes.compareAndSet(current, current + byteSize)) {
                return;
            }
        }
    }

    private void releaseBytes(long byteSize) {
        while (true) {
            long current = usedBytes.get();
            long next = current - byteSize;
            if (next < 0L) {
                next = 0L;
            }
            if (usedBytes.compareAndSet(current, next)) {
                return;
            }
        }
    }

    private void requireOpen() {
        if ((state.get() & (CLOSED_BIT | CLOSING_BIT)) != 0L) {
            throw new IllegalStateException("bounded arena is closed or closing.");
        }
    }

    static boolean isView(SegmentAllocator allocator) {
        return allocator instanceof BoundedView;
    }

    private static long requireCap(long maxBytes) {
        if (maxBytes <= 0L) {
            throw new IllegalArgumentException("maxBytes must be positive: " + maxBytes);
        }
        return maxBytes;
    }

    // Arena handle: every allocate counts; close closes the bounded arena.
    private static final class BoundedView implements Arena {
        private final BoundedArena owner;
        private final Arena inner;

        private BoundedView(BoundedArena owner, Arena inner) {
            this.owner = owner;
            this.inner = inner;
        }

        @Override
        public MemorySegment allocate(long byteSize, long byteAlignment) {
            return owner.allocate(byteSize, byteAlignment);
        }

        @Override
        public MemorySegment allocate(long byteSize) {
            return owner.allocate(byteSize, 8L);
        }

        @Override
        public MemorySegment.Scope scope() {
            return inner.scope();
        }

        @Override
        public void close() {
            owner.close();
        }
    }
}
