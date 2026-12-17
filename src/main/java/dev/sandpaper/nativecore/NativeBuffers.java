package dev.sandpaper.nativecore;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.SegmentAllocator;
import java.lang.foreign.ValueLayout;
import java.util.Objects;

public final class NativeBuffers {
    // The alignment every bridge allocation uses by default.
    public static final long DEFAULT_ALIGNMENT = 8L;

    private NativeBuffers() {
    }

    public static BoundedArena confined(long maxBytes) {
        return BoundedArena.confined(maxBytes);
    }

    public static BoundedArena shared(long maxBytes) {
        return BoundedArena.shared(maxBytes);
    }

    // Copy one segment into fresh memory at eight byte alignment.
    public static MemorySegment copyOf(SegmentAllocator allocator, MemorySegment source) {
        return copyOf(allocator, source, DEFAULT_ALIGNMENT);
    }

    // Copy one segment into fresh memory at the given alignment.
    public static MemorySegment copyOf(SegmentAllocator allocator, MemorySegment source, long alignment) {
        Objects.requireNonNull(allocator, "allocator");
        Objects.requireNonNull(source, "source");
        // A refused source must charge nothing.
        if (source.byteSize() > 0L) {
            source.get(ValueLayout.JAVA_BYTE, 0L);
        }
        long byteSize = source.byteSize();
        MemorySegment copy = allocator.allocate(byteSize, alignment);
        MemorySegment.copy(source, 0L, copy, 0L, byteSize);
        return copy;
    }

    // Allocate one zeroed segment at the given alignment.
    public static MemorySegment allocateZeroed(SegmentAllocator allocator, long byteSize, long alignment) {
        Objects.requireNonNull(allocator, "allocator");
        if (byteSize < 0L) {
            throw new IllegalArgumentException("byteSize must not be negative: " + byteSize);
        }
        if (alignment < 1L || (alignment & (alignment - 1L)) != 0L) {
            throw new IllegalArgumentException("alignment must be a power of two: " + alignment);
        }
        MemorySegment segment = allocator.allocate(byteSize, alignment);
        if (!BoundedArena.isView(allocator)) {
            segment.fill((byte) 0);
        }
        return segment;
    }
}
