package dev.sandpaper.nativecore;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.SegmentAllocator;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.VarHandle;
import java.util.Objects;

public final class NativeMpscRing {
    public static final long HEAD_OFFSET = 0L;

    public static final long TAIL_OFFSET = 64L;

    public static final long SLOTS_OFFSET = 128L;

    // The bytes one slot sequence number takes.
    public static final long SEQUENCE_BYTES = 8L;

    // Skipped slot word: position minus this distance; no legal match.
    private static final long SKIP_DISTANCE = 1L;

    private static final VarHandle LONG_VIEW =
            ValueLayout.JAVA_LONG.varHandle();

    private final MemorySegment memory;
    private final int capacitySlots;
    private final int slotStride;
    private final long mask;
    private final long slotBytes;

    public NativeMpscRing(MemorySegment memory, int capacitySlots, int slotStride) {
        this(memory, capacitySlots, slotStride, true);
    }

    private NativeMpscRing(MemorySegment memory, int capacitySlots, int slotStride, boolean initialize) {
        NativeRingSupport.checkAlignedNative(memory);
        checkShape(capacitySlots, slotStride);
        long needed = layoutBytes(capacitySlots, slotStride);
        NativeRingSupport.checkByteSize(memory, needed);
        this.memory = memory;
        this.capacitySlots = capacitySlots;
        this.slotStride = slotStride;
        this.mask = capacitySlots - 1L;
        this.slotBytes = SEQUENCE_BYTES + slotStride;
        if (initialize) {
            LONG_VIEW.setRelease(memory, HEAD_OFFSET, 0L);
            LONG_VIEW.setRelease(memory, TAIL_OFFSET, 0L);
            for (int index = 0; index < capacitySlots; index++) {
                LONG_VIEW.setRelease(memory, SLOTS_OFFSET + (long) index * this.slotBytes, (long) index);
            }
        }
    }

    // Read only attach to live ring; checks tail against head.
    public static NativeMpscRing attach(MemorySegment memory, int capacitySlots, int slotStride) {
        NativeRingSupport.checkAlignedNative(memory);
        checkShape(capacitySlots, slotStride);
        long needed = layoutBytes(capacitySlots, slotStride);
        NativeRingSupport.checkByteSize(memory, needed);
        NativeRingSupport.checkAttachCounters(memory, LONG_VIEW, HEAD_OFFSET, TAIL_OFFSET);
        return new NativeMpscRing(memory, capacitySlots, slotStride, false);
    }

    public static NativeMpscRing allocate(SegmentAllocator allocator, int capacitySlots, int slotStride) {
        Objects.requireNonNull(allocator, "allocator");
        MemorySegment memory = allocator.allocate(layoutBytes(capacitySlots, slotStride), 64L);
        memory.fill((byte) 0);
        return new NativeMpscRing(memory, capacitySlots, slotStride);
    }

    // The bytes one ring of this shape needs.
    public static long layoutBytes(int capacitySlots, int slotStride) {
        checkShape(capacitySlots, slotStride);
        return SLOTS_OFFSET + (long) capacitySlots * (SEQUENCE_BYTES + slotStride);
    }

    // Claim one slot, write one record of exactly slotStride bytes.
    public boolean tryOffer(MemorySegment src) {
        Objects.requireNonNull(src, "src");
        if (src.byteSize() != slotStride) {
            throw new IllegalArgumentException("record of " + src.byteSize()
                    + " bytes does not match slot stride " + slotStride);
        }
        while (true) {
            long position = (long) LONG_VIEW.getAcquire(memory, TAIL_OFFSET);
            long sequenceOffset = sequenceOffset(position);
            long sequence = (long) LONG_VIEW.getAcquire(memory, sequenceOffset);
            long difference = sequence - position;
            if (difference == 0L) {
                if (LONG_VIEW.compareAndSet(memory, TAIL_OFFSET, position, position + 1L)) {
                    boolean written = false;
                    try {
                        MemorySegment.copy(src, 0L, memory, sequenceOffset + SEQUENCE_BYTES,
                                (long) slotStride);
                        written = true;
                    } finally {
                        if (!written) {
                            LONG_VIEW.setRelease(memory, sequenceOffset, position - SKIP_DISTANCE);
                        }
                    }
                    LONG_VIEW.setRelease(memory, sequenceOffset, position + 1L);
                    return true;
                }
            } else if (difference < 0L) {
                // A skip mark is stale once the tail passes it.
                long tail = (long) LONG_VIEW.getAcquire(memory, TAIL_OFFSET);
                if (tail == position) {
                    return false;
                }
            } else {
                requireMovingTail(sequence, position);
            }
        }
    }

    // Poll one record, moving past a skipped slot.
    public boolean tryPoll(MemorySegment dst) {
        Objects.requireNonNull(dst, "dst");
        if (dst.byteSize() < slotStride) {
            throw new IllegalArgumentException("destination of " + dst.byteSize()
                    + " bytes is smaller than slot stride " + slotStride);
        }
        while (true) {
            long head = (long) LONG_VIEW.get(memory, HEAD_OFFSET);
            long sequenceOffset = sequenceOffset(head);
            long sequence = (long) LONG_VIEW.getAcquire(memory, sequenceOffset);
            long difference = sequence - head;
            if (difference == 1L) {
                MemorySegment.copy(memory, sequenceOffset + SEQUENCE_BYTES, dst, 0L,
                        (long) slotStride);
                LONG_VIEW.setRelease(memory, sequenceOffset, head + capacitySlots);
                LONG_VIEW.setRelease(memory, HEAD_OFFSET, head + 1L);
                return true;
            }
            if (difference != -SKIP_DISTANCE) {
                return false;
            }
            LONG_VIEW.setRelease(memory, sequenceOffset, head + capacitySlots);
            LONG_VIEW.setRelease(memory, HEAD_OFFSET, head + 1L);
        }
    }

    // Claim the free prefix with 1 tail CAS; return count.
    public int offerBatch(MemorySegment src, int records) {
        Objects.requireNonNull(src, "src");
        checkBatch("source", src, records);
        int wanted = Math.min(records, capacitySlots);
        while (wanted > 0) {
            long position = (long) LONG_VIEW.getAcquire(memory, TAIL_OFFSET);
            long sequence = position;
            int count = 0;
            while (count < wanted) {
                sequence = (long) LONG_VIEW.getAcquire(memory, sequenceOffset(position + count));
                if (sequence != position + count) {
                    break;
                }
                count++;
            }
            if (count > 0) {
                if (LONG_VIEW.compareAndSet(memory, TAIL_OFFSET, position, position + count)) {
                    publishBatch(src, position, count);
                    return count;
                }
            } else if (sequence - position < 0L) {
                if ((long) LONG_VIEW.getAcquire(memory, TAIL_OFFSET) == position) {
                    return 0;
                }
            } else {
                requireMovingTail(sequence, position);
            }
        }
        return 0;
    }

    // Consume one ring prefix with one head store.
    public int drainBatch(MemorySegment dst, int records) {
        Objects.requireNonNull(dst, "dst");
        checkBatch("destination", dst, records);
        long start = (long) LONG_VIEW.get(memory, HEAD_OFFSET);
        long head = start;
        int count = 0;
        while (count < records && head - start < capacitySlots) {
            long sequenceOffset = sequenceOffset(head);
            long difference = (long) LONG_VIEW.getAcquire(memory, sequenceOffset) - head;
            if (difference == 1L) {
                MemorySegment.copy(memory, sequenceOffset + SEQUENCE_BYTES, dst,
                        (long) count * slotStride, (long) slotStride);
                count++;
            } else if (difference != -SKIP_DISTANCE) {
                break;
            }
            head++;
        }
        // Keep the entire prefix until all copies succeed.
        for (long position = start; position != head; position++) {
            LONG_VIEW.setRelease(memory, sequenceOffset(position), position + capacitySlots);
        }
        if (head != start) {
            LONG_VIEW.setRelease(memory, HEAD_OFFSET, head);
        }
        return count;
    }

    private void checkBatch(String side, MemorySegment segment, int records) {
        if (records < 0) {
            throw new IllegalArgumentException("records must not be negative: " + records);
        }
        long needed = (long) records * (long) slotStride;
        if (segment.byteSize() < needed) {
            throw new IllegalArgumentException(side + " of " + segment.byteSize()
                    + " bytes is smaller than " + needed);
        }
    }

    // A failed copy skips every claimed slot.
    private void publishBatch(MemorySegment src, long position, int count) {
        boolean written = false;
        try {
            for (int index = 0; index < count; index++) {
                MemorySegment.copy(src, (long) index * slotStride, memory,
                        sequenceOffset(position + index) + SEQUENCE_BYTES, (long) slotStride);
            }
            written = true;
        } finally {
            long mark = written ? 1L : -SKIP_DISTANCE;
            for (int index = 0; index < count; index++) {
                long at = position + index;
                LONG_VIEW.setRelease(memory, sequenceOffset(at), at + mark);
            }
        }
    }

    // Claim one slot in place; null when full.
    public Claim claim() {
        while (true) {
            long position = (long) LONG_VIEW.getAcquire(memory, TAIL_OFFSET);
            long sequenceOffset = sequenceOffset(position);
            long sequence = (long) LONG_VIEW.getAcquire(memory, sequenceOffset);
            long difference = sequence - position;
            if (difference == 0L) {
                if (LONG_VIEW.compareAndSet(memory, TAIL_OFFSET, position, position + 1L)) {
                    return new Claim(this, position, sequenceOffset);
                }
            } else if (difference < 0L) {
                // A skip mark is stale once the tail passes it.
                long tail = (long) LONG_VIEW.getAcquire(memory, TAIL_OFFSET);
                if (tail == position) {
                    return null;
                }
            } else {
                requireMovingTail(sequence, position);
            }
        }
    }

    public int capacity() {
        return capacitySlots;
    }

    // The bytes each slot payload holds.
    public int slotStride() {
        return slotStride;
    }

    // The bytes one slot takes, sequence included.
    public long slotBytes() {
        return slotBytes;
    }

    public MemorySegment memory() {
        return memory;
    }

    private long sequenceOffset(long position) {
        return SLOTS_OFFSET + (position & mask) * slotBytes;
    }

    private void requireMovingTail(long sequence, long position) {
        long tail = (long) LONG_VIEW.getAcquire(memory, TAIL_OFFSET);
        if (tail == position) {
            throw new IllegalStateException("ring slot sequence " + sequence
                    + " is ahead of a frozen tail " + position);
        }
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

    // One claimed slot; close without commit publishes the skip mark.
    public static final class Claim implements AutoCloseable {
        private final NativeMpscRing ring;
        private final long position;
        private final long sequenceOffset;
        private boolean done;

        private Claim(NativeMpscRing ring, long position, long sequenceOffset) {
            this.ring = ring;
            this.position = position;
            this.sequenceOffset = sequenceOffset;
        }

        // The payload bytes of the claimed slot, written in place.
        public MemorySegment segment() {
            return ring.memory.asSlice(sequenceOffset + SEQUENCE_BYTES, (long) ring.slotStride);
        }

        // Publish the claimed slot; a second call does nothing.
        public void commit() {
            if (done) {
                return;
            }
            done = true;
            LONG_VIEW.setRelease(ring.memory, sequenceOffset, position + 1L);
        }

        // Publish the claimed slot as skipped when no commit happened.
        @Override
        public void close() {
            if (done) {
                return;
            }
            done = true;
            LONG_VIEW.setRelease(ring.memory, sequenceOffset, position - SKIP_DISTANCE);
        }
    }
}
