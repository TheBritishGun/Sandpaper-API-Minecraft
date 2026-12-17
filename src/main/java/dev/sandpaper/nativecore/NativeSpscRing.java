package dev.sandpaper.nativecore;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.SegmentAllocator;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.VarHandle;
import java.util.Objects;

public final class NativeSpscRing {
    public static final long HEAD_OFFSET = 0L;

    public static final long TAIL_OFFSET = 64L;

    public static final long PAYLOAD_OFFSET = 128L;

    private static final VarHandle LONG_VIEW =
            ValueLayout.JAVA_LONG.varHandle();

    private final MemorySegment memory;
    private final int capacitySlots;
    private final int slotStride;
    private final long mask;
    // Producer thread only; a handoff needs its own order.
    private boolean claimed;

    // Initialize a fresh ring over caller owned memory.
    public NativeSpscRing(MemorySegment memory, int capacitySlots, int slotStride) {
        this(memory, capacitySlots, slotStride, true);
    }

    private NativeSpscRing(MemorySegment memory, int capacitySlots, int slotStride, boolean initialize) {
        NativeRingSupport.checkAlignedNative(memory);
        checkShape(capacitySlots, slotStride);
        long needed = layoutBytes(capacitySlots, slotStride);
        NativeRingSupport.checkByteSize(memory, needed);
        this.memory = memory;
        this.capacitySlots = capacitySlots;
        this.slotStride = slotStride;
        this.mask = capacitySlots - 1L;
        if (initialize) {
            LONG_VIEW.setRelease(memory, HEAD_OFFSET, 0L);
            LONG_VIEW.setRelease(memory, TAIL_OFFSET, 0L);
        }
    }

    // Read only attach; checks tail against head, not slot contents.
    public static NativeSpscRing attach(MemorySegment memory, int capacitySlots, int slotStride) {
        NativeRingSupport.checkAlignedNative(memory);
        checkShape(capacitySlots, slotStride);
        long needed = layoutBytes(capacitySlots, slotStride);
        NativeRingSupport.checkByteSize(memory, needed);
        NativeRingSupport.checkAttachCounters(memory, LONG_VIEW, HEAD_OFFSET, TAIL_OFFSET);
        return new NativeSpscRing(memory, capacitySlots, slotStride, false);
    }

    public static NativeSpscRing allocate(SegmentAllocator allocator, int capacitySlots, int slotStride) {
        Objects.requireNonNull(allocator, "allocator");
        MemorySegment memory = NativeBuffers.allocateZeroed(allocator, layoutBytes(capacitySlots, slotStride), 64L);
        return new NativeSpscRing(memory, capacitySlots, slotStride);
    }

    // The bytes one ring of this shape needs.
    public static long layoutBytes(int capacitySlots, int slotStride) {
        checkShape(capacitySlots, slotStride);
        return PAYLOAD_OFFSET + (long) capacitySlots * slotStride;
    }

    // Offer one record of exactly slotStride bytes.
    public boolean tryOffer(MemorySegment src) {
        Objects.requireNonNull(src, "src");
        if (src.byteSize() != slotStride) {
            throw new IllegalArgumentException("record of " + src.byteSize()
                    + " bytes does not match slot stride " + slotStride);
        }
        requireUnclaimed();
        long head = (long) LONG_VIEW.getAcquire(memory, HEAD_OFFSET);
        long tail = (long) LONG_VIEW.get(memory, TAIL_OFFSET);
        long pending = tail - head;
        if (pending < 0L || pending > (long) capacitySlots) {
            throw new IllegalStateException("ring counters are inconsistent: head " + head
                    + ", tail " + tail + ", capacity " + capacitySlots);
        }
        if (pending >= capacitySlots) {
            return false;
        }
        MemorySegment.copy(src, 0L, memory, slotOffset(tail), (long) slotStride);
        LONG_VIEW.setRelease(memory, TAIL_OFFSET, tail + 1L);
        return true;
    }

    // Poll one record of exactly slotStride bytes.
    public boolean tryPoll(MemorySegment dst) {
        Objects.requireNonNull(dst, "dst");
        if (dst.byteSize() < slotStride) {
            throw new IllegalArgumentException("destination of " + dst.byteSize()
                    + " bytes is smaller than slot stride " + slotStride);
        }
        long tail = (long) LONG_VIEW.getAcquire(memory, TAIL_OFFSET);
        long head = (long) LONG_VIEW.get(memory, HEAD_OFFSET);
        long pending = tail - head;
        if (pending < 0L || pending > (long) capacitySlots) {
            throw new IllegalStateException("ring counters are inconsistent: head " + head
                    + ", tail " + tail + ", capacity " + capacitySlots);
        }
        if (pending <= 0L) {
            return false;
        }
        MemorySegment.copy(memory, slotOffset(head), dst, 0L, (long) slotStride);
        LONG_VIEW.setRelease(memory, HEAD_OFFSET, head + 1L);
        return true;
    }

    // Estimate on threads that own neither counter.
    public long size() {
        return (long) LONG_VIEW.getAcquire(memory, TAIL_OFFSET)
                - (long) LONG_VIEW.getAcquire(memory, HEAD_OFFSET);
    }

    public int capacity() {
        return capacitySlots;
    }

    // The bytes each slot holds.
    public int slotStride() {
        return slotStride;
    }

    public MemorySegment memory() {
        return memory;
    }

    // Producer half; one writer thread owns its cached head.
    public Producer producer() {
        return new Producer(this);
    }

    // Consumer half; one reader thread owns its cached tail.
    public Consumer consumer() {
        return new Consumer(this);
    }

    private void requireUnclaimed() {
        if (claimed) {
            throw new IllegalStateException("one slot is already claimed.");
        }
    }

    private long slotOffset(long sequence) {
        return PAYLOAD_OFFSET + (sequence & mask) * (long) slotStride;
    }

    private static void checkShape(int capacitySlots, int slotStride) {
        if (capacitySlots < 2 || (capacitySlots & (capacitySlots - 1)) != 0) {
            throw new IllegalArgumentException("capacitySlots must be a power of two of at least two: "
                    + capacitySlots);
        }
        if (slotStride < 1 || slotStride % 8 != 0) {
            throw new IllegalArgumentException("slotStride must be a positive multiple of eight: "
                    + slotStride);
        }
    }

    // The producer half: cached head, claim, batch publish.
    public static final class Producer {
        private final NativeSpscRing ring;
        private long cachedHead;
        private long claimTail;

        private Producer(NativeSpscRing ring) {
            this.ring = ring;
            this.cachedHead = (long) LONG_VIEW.getAcquire(ring.memory, HEAD_OFFSET);
        }

        // Offer one record of exactly slotStride bytes.
        public boolean tryOffer(MemorySegment src) {
            Objects.requireNonNull(src, "src");
            if (src.byteSize() != (long) ring.slotStride) {
                throw new IllegalArgumentException("record of " + src.byteSize()
                        + " bytes does not match slot stride " + ring.slotStride);
            }
            if (!admit()) {
                return false;
            }
            MemorySegment.copy(src, 0L, ring.memory, ring.slotOffset(claimTail),
                    (long) ring.slotStride);
            LONG_VIEW.setRelease(ring.memory, TAIL_OFFSET, claimTail + 1L);
            return true;
        }

        // Claim the next slot in place; null when full.
        public Claim claim() {
            if (!admit()) {
                return null;
            }
            Claim claim = new Claim(ring, claimTail, ring.memory.asSlice(ring.slotOffset(claimTail),
                    (long) ring.slotStride));
            ring.claimed = true;
            return claim;
        }

        // Publish records with one tail store; returns the count.
        public int offerBatch(MemorySegment src, int records) {
            Objects.requireNonNull(src, "src");
            if (records < 0) {
                throw new IllegalArgumentException("records must not be negative: " + records);
            }
            long needed = (long) records * (long) ring.slotStride;
            if (src.byteSize() < needed) {
                throw new IllegalArgumentException("source of " + src.byteSize()
                        + " bytes is smaller than " + needed);
            }
            if (!admit()) {
                return 0;
            }
            long pending = claimTail - cachedHead;
            if (pending < 0L || pending > (long) ring.capacitySlots) {
                throw new IllegalStateException("ring counters are inconsistent: head " + cachedHead
                        + ", tail " + claimTail + ", capacity " + ring.capacitySlots);
            }
            long room = (long) ring.capacitySlots - pending;
            if ((long) records > room) {
                long head = (long) LONG_VIEW.getAcquire(ring.memory, HEAD_OFFSET);
                long refreshedPending = claimTail - head;
                if (refreshedPending < 0L || refreshedPending > (long) ring.capacitySlots) {
                    throw new IllegalStateException("ring counters are inconsistent: head " + head
                            + ", tail " + claimTail + ", capacity " + ring.capacitySlots);
                }
                cachedHead = head;
                room = (long) ring.capacitySlots - refreshedPending;
            }
            int count = (int) Math.min((long) records, room);
            if (count == 0) {
                return 0;
            }
            // At most 2 bulk runs, split at the wrap.
            long first = Math.min((long) count, ring.capacitySlots - (claimTail & ring.mask));
            MemorySegment.copy(src, 0L, ring.memory, ring.slotOffset(claimTail), first * ring.slotStride);
            if (first < count) {
                MemorySegment.copy(src, first * ring.slotStride, ring.memory, PAYLOAD_OFFSET,
                        (count - first) * ring.slotStride);
            }
            LONG_VIEW.setRelease(ring.memory, TAIL_OFFSET, claimTail + (long) count);
            return count;
        }

        private boolean admit() {
            ring.requireUnclaimed();
            long tail = (long) LONG_VIEW.get(ring.memory, TAIL_OFFSET);
            long cachedPending = tail - cachedHead;
            if (cachedPending >= 0L && cachedPending < (long) ring.capacitySlots) {
                claimTail = tail;
                return true;
            }
            long head = (long) LONG_VIEW.getAcquire(ring.memory, HEAD_OFFSET);
            long pending = tail - head;
            if (pending < 0L || pending > (long) ring.capacitySlots) {
                throw new IllegalStateException("ring counters are inconsistent: head " + head
                        + ", tail " + tail + ", capacity " + ring.capacitySlots);
            }
            cachedHead = head;
            claimTail = tail;
            return pending < (long) ring.capacitySlots;
        }
    }

    // One claimed slot; an uncommitted claim publishes nothing.
    public static final class Claim implements AutoCloseable {
        private final NativeSpscRing ring;
        private final long position;
        private final MemorySegment segment;
        private boolean done;

        private Claim(NativeSpscRing ring, long position, MemorySegment segment) {
            this.ring = ring;
            this.position = position;
            this.segment = segment;
        }

        // The payload bytes of the claimed slot, written in place.
        public MemorySegment segment() {
            return segment;
        }

        // Publish the claimed slot; a second call does nothing.
        public void commit() {
            if (done) {
                return;
            }
            done = true;
            try {
                LONG_VIEW.setRelease(ring.memory, TAIL_OFFSET, position + 1L);
            } finally {
                ring.claimed = false;
            }
        }

        // Release the hold without publishing; the tail does not move.
        @Override
        public void close() {
            if (done) {
                return;
            }
            done = true;
            ring.claimed = false;
        }
    }

    // The consumer half: cached tail, poll and batch consume.
    public static final class Consumer {
        private final MemorySegment memory;
        private final int capacitySlots;
        private final int slotStride;
        private final long mask;
        private long cachedTail;
        private long head;

        private Consumer(NativeSpscRing ring) {
            this.memory = ring.memory;
            this.capacitySlots = ring.capacitySlots;
            this.slotStride = ring.slotStride;
            this.mask = ring.mask;
            this.cachedTail = (long) LONG_VIEW.getAcquire(memory, TAIL_OFFSET);
        }


        // Exact only on the consumer thread.
        public long pending() {
            long tail = (long) LONG_VIEW.getAcquire(memory, TAIL_OFFSET);
            long head = (long) LONG_VIEW.get(memory, HEAD_OFFSET);
            long pending = tail - head;
            if (pending < 0L || pending > (long) capacitySlots) {
                throw new IllegalStateException("ring counters are inconsistent: head " + head
                        + ", tail " + tail + ", capacity " + capacitySlots);
            }
            cachedTail = tail;
            return pending;
        }

        // Poll one record of exactly slotStride bytes.
        public boolean tryPoll(MemorySegment dst) {
            Objects.requireNonNull(dst, "dst");
            if (dst.byteSize() < (long) slotStride) {
                throw new IllegalArgumentException("destination of " + dst.byteSize()
                        + " bytes is smaller than slot stride " + slotStride);
            }
            if (!admit(1L)) {
                return false;
            }
            MemorySegment.copy(memory, slotOffset(head), dst, 0L,
                    (long) slotStride);
            LONG_VIEW.setRelease(memory, HEAD_OFFSET, head + 1L);
            return true;
        }

        // Consume records with one head store; returns the count.
        public int pollBatch(MemorySegment dst, int records) {
            Objects.requireNonNull(dst, "dst");
            if (records < 0) {
                throw new IllegalArgumentException("records must not be negative: " + records);
            }
            long needed = (long) records * (long) slotStride;
            if (dst.byteSize() < needed) {
                throw new IllegalArgumentException("destination of " + dst.byteSize()
                        + " bytes is smaller than " + needed);
            }
            if (!admit((long) records)) {
                return 0;
            }
            long pending = cachedTail - head;
            if (pending < 0L || pending > (long) capacitySlots) {
                throw new IllegalStateException("ring counters are inconsistent: head " + head
                        + ", tail " + cachedTail + ", capacity " + capacitySlots);
            }
            int count = (int) Math.min((long) records, pending);
            if (count == 0) {
                return 0;
            }
            // At most 2 bulk runs, split at the wrap.
            long first = Math.min((long) count, capacitySlots - (head & mask));
            MemorySegment.copy(memory, slotOffset(head), dst, 0L, first * slotStride);
            if (first < count) {
                MemorySegment.copy(memory, PAYLOAD_OFFSET, dst, first * slotStride,
                        (count - first) * slotStride);
            }
            LONG_VIEW.setRelease(memory, HEAD_OFFSET, head + (long) count);
            return count;
        }

        // Read the shared tail when the cache covers too few.
        private boolean admit(long wanted) {
            head = (long) LONG_VIEW.get(memory, HEAD_OFFSET);
            long cachedPending = cachedTail - head;
            if (wanted > 0L && cachedPending >= wanted && cachedPending <= (long) capacitySlots) {
                return true;
            }
            long tail = (long) LONG_VIEW.getAcquire(memory, TAIL_OFFSET);
            long pending = tail - head;
            if (pending < 0L || pending > (long) capacitySlots) {
                throw new IllegalStateException("ring counters are inconsistent: head " + head
                        + ", tail " + tail + ", capacity " + capacitySlots);
            }
            cachedTail = tail;
            return pending > 0L;
        }

        private long slotOffset(long sequence) {
            return PAYLOAD_OFFSET + (sequence & mask) * (long) slotStride;
        }
    }
}
