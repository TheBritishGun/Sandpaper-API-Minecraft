package dev.sandpaper.nativecore;

import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SegmentAllocator;
import java.lang.foreign.StructLayout;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.VarHandle;
import java.util.Objects;

public final class SliceLayout {
    public static final StructLayout LAYOUT = MemoryLayout.structLayout(
            ValueLayout.ADDRESS.withName("ptr"),
            ValueLayout.JAVA_LONG.withName("len"));

    // The byte size of one slice struct.
    public static final long BYTE_SIZE = LAYOUT.byteSize();

    public static final VarHandle PTR = LAYOUT.varHandle(MemoryLayout.PathElement.groupElement("ptr"));

    public static final VarHandle LEN = LAYOUT.varHandle(MemoryLayout.PathElement.groupElement("len"));

    private SliceLayout() {
    }

    public static MemorySegment allocate(SegmentAllocator allocator) {
        Objects.requireNonNull(allocator, "allocator");
        return allocator.allocate(LAYOUT);
    }

    public static MemorySegment getPtr(MemorySegment slice) {
        Objects.requireNonNull(slice, "slice");
        return (MemorySegment) PTR.get(slice, 0L);
    }

    public static void setPtr(MemorySegment slice, MemorySegment data) {
        Objects.requireNonNull(slice, "slice");
        Objects.requireNonNull(data, "data");
        PTR.set(slice, 0L, data);
    }

    // The length one slice holds, refused above the signed maximum.
    public static long getLen(MemorySegment slice) {
        Objects.requireNonNull(slice, "slice");
        long len = (long) LEN.get(slice, 0L);
        if (len < 0L) {
            throw new IllegalStateException("slice length is above the signed long maximum: "
                    + Long.toUnsignedString(len));
        }
        return len;
    }

    public static void setLen(MemorySegment slice, long len) {
        Objects.requireNonNull(slice, "slice");
        if (len < 0L) {
            throw new IllegalArgumentException("len must not be negative: " + len);
        }
        LEN.set(slice, 0L, len);
    }

    public static void write(MemorySegment slice, MemorySegment data) {
        Objects.requireNonNull(slice, "slice");
        Objects.requireNonNull(data, "data");
        setPtr(slice, data);
        setLen(slice, data.byteSize());
    }
}
