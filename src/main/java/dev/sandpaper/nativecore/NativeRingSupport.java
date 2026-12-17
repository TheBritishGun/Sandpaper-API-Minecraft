package dev.sandpaper.nativecore;

import java.lang.foreign.MemorySegment;
import java.lang.invoke.VarHandle;
import java.util.Objects;

final class NativeRingSupport {
    private NativeRingSupport() {
    }

    // Check null first, before the shape checks.
    static void checkAlignedNative(MemorySegment memory) {
        Objects.requireNonNull(memory, "memory");
        if (!memory.isNative()) {
            throw new IllegalArgumentException("ring memory must be a native segment.");
        }
        if (memory.address() % 8L != 0L) {
            throw new IllegalArgumentException("ring memory must be eight byte aligned.");
        }
    }

    static void checkByteSize(MemorySegment memory, long needed) {
        if (memory.byteSize() < needed) {
            throw new IllegalArgumentException("ring memory holds " + memory.byteSize()
                    + " bytes, needs " + needed);
        }
    }

    // Tail never trails head; head moves, so no upper bound.
    static void checkAttachCounters(MemorySegment memory, VarHandle longView, long headOffset,
            long tailOffset) {
        long head = (long) longView.getAcquire(memory, headOffset);
        long tail = (long) longView.getAcquire(memory, tailOffset);
        if (tail - head < 0L) {
            throw new IllegalArgumentException("ring counters are inconsistent: head " + head
                    + ", tail " + tail);
        }
    }
}
