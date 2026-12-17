package dev.sandpaper.font;

import dev.sandpaper.font.FontCompositeGraph.Bounds;
import dev.sandpaper.font.FontSafetyGate.Bad;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

final class FontGlyphs {
    static final int MAX_POINTS_AT = 6;
    static final int MAX_CONTOURS_AT = 8;
    static final int GLYPH_COUNT_AT = 4;
    private static final int GLYPH_HEADER_BYTES = 10;
    private static final int WORD_ARGS = 0x0001;
    private static final int XY_ARGS = 0x0002;
    private static final int SCALE = 0x0008;
    private static final int MORE = 0x0020;
    private static final int XY_SCALE = 0x0040;
    private static final int MATRIX = 0x0080;
    private static final int INSTRUCTIONS = 0x0100;
    private static final int SCALED_OFFSETS = 0x1800;
    private static final int RESERVED_COMPONENT_FLAGS = 0xE010;
    private static final int REPEAT = 0x08;
    // One nibble per x/y short and same bit mix.
    private static final long COORDINATE_BYTES = 0x2110_2312_2132_2334L;

    // Rows by glyph id; end 0 marks empty.
    private static final class Outlines {
        final int[] start;
        final int[] end;
        final int[] instructionAt;
        final int[] instructionBytes;
        final int[] shape;
        final long[][] parts;

        Outlines(int count) {
            start = new int[count];
            end = new int[count];
            instructionAt = new int[count];
            instructionBytes = new int[count];
            shape = new int[count];
            parts = new long[count][];
        }

        int size(int id) {
            return end[id] - start[id] - instructionBytes[id];
        }

        void put(int id, int from, int to, int programAt, int programBytes) {
            start[id] = from;
            end[id] = to;
            instructionAt[id] = programAt;
            instructionBytes[id] = programBytes;
        }
    }

    private final ByteBuffer bytes;
    private final Outlines glyphs;
    private final boolean shortLoca;
    private final int length;
    private final int programs;
    private final Bounds bounds;

    private FontGlyphs(ByteBuffer bytes, Outlines glyphs, boolean shortLoca, int length, int programs, Bounds bounds) {
        this.bytes = bytes;
        this.glyphs = glyphs;
        this.shortLoca = shortLoca;
        this.length = length;
        this.programs = programs;
        this.bounds = bounds;
    }

    static FontGlyphs read(ByteBuffer glyf, ByteBuffer loca, ByteBuffer maxp, boolean shortLoca, boolean verify)
            throws Bad {
        int count = u16(maxp, GLYPH_COUNT_AT);
        int needed = (count + 1) * (shortLoca ? 2 : 4);
        if (glyf.limit() == 0 || loca.limit() < needed || location(loca, 0, shortLoca) != 0) {
            throw new Bad("loca size or first offset");
        }
        Outlines glyphs = new Outlines(count);
        int programs = 0;
        int references = 0;
        int length = 0;
        int start = 0;
        for (int id = 0; id < count; id++) {
            long end = location(loca, id + 1, shortLoca);
            if (end < start || end > glyf.limit()) {
                throw new Bad("loca span for glyph " + id);
            }
            if (end == start) {
                continue;
            }
            if (parse(glyphs, id, glyf, start, (int) end, maxp)) {
                if (verify) {
                    throw new Bad("sanitized glyph contains an instruction program");
                }
                programs++;
            }
            long[] parts = glyphs.parts[id];
            if (parts != null) {
                references += parts.length;
                if (references > FontCompositeGraph.MAX_FACE_COMPONENTS) {
                    throw new Bad("face composite reference budget");
                }
            }
            length += padded(glyphs.size(id), shortLoca);
            start = (int) end;
        }
        if (shortLoca && length > 0x1FFFE) {
            throw new Bad("short loca offset overflow");
        }
        return new FontGlyphs(glyf, glyphs, shortLoca, length, programs,
                FontCompositeGraph.measure(glyphs.shape, glyphs.parts));
    }

    int glyfLength() {
        return length;
    }

    int locaLength() {
        return (glyphs.end.length + 1) * (shortLoca ? 2 : 4);
    }

    int programs() {
        return programs;
    }

    Bounds bounds() {
        return bounds;
    }

    void write(ByteBuffer out, int glyfAt, int locaAt) {
        ByteBuffer outlines = out.slice(glyfAt, glyfLength()).order(ByteOrder.BIG_ENDIAN);
        ByteBuffer locations = out.slice(locaAt, locaLength()).order(ByteOrder.BIG_ENDIAN);
        for (int id = 0; id < glyphs.end.length; id++) {
            writeLocation(locations, outlines.position());
            if (glyphs.end[id] != 0) {
                int end = outlines.position() + padded(glyphs.size(id), shortLoca);
                writeGlyph(outlines, id);
                outlines.position(end);
            }
        }
        writeLocation(locations, outlines.position());
    }

    private void writeLocation(ByteBuffer locations, int at) {
        if (shortLoca) {
            locations.putShort((short) (at / 2));
        } else {
            locations.putInt(at);
        }
    }

    private void writeGlyph(ByteBuffer out, int id) {
        int start = glyphs.start[id];
        long[] parts = glyphs.parts[id];
        if (parts != null) {
            int base = out.position();
            out.put(bytes.slice(start, glyphs.size(id)));
            int at = base + GLYPH_HEADER_BYTES;
            int count = parts.length;
            for (int i = 0; i < count; i++) {
                int flags = u16(out, at);
                out.putShort(at, (short) (flags & ~INSTRUCTIONS));
                at += componentSize(flags);
            }
        } else if (glyphs.instructionBytes[id] > 0) {
            int at = glyphs.instructionAt[id];
            out.put(bytes.slice(start, at - start));
            out.putShort((short) 0);
            int tail = at + 2 + glyphs.instructionBytes[id];
            out.put(bytes.slice(tail, glyphs.end[id] - tail));
        } else {
            out.put(bytes.slice(start, glyphs.size(id)));
        }
    }

    // True when the glyph carries an instruction program.
    private static boolean parse(Outlines into, int id, ByteBuffer glyf, int start, int end, ByteBuffer maxp)
            throws Bad {
        if (end - start < GLYPH_HEADER_BYTES) {
            throw new Bad("truncated glyph header");
        }
        int contours = glyf.getShort(start);
        if (contours == -1) {
            return composite(into, id, glyf, start, end, u16(maxp, GLYPH_COUNT_AT));
        }
        if (contours < 0 || contours > u16(maxp, MAX_CONTOURS_AT)) {
            throw new Bad("glyph contour count");
        }
        return simple(into, id, glyf, start, end, contours, u16(maxp, MAX_POINTS_AT));
    }

    private static boolean simple(Outlines into, int id, ByteBuffer glyf, int start, int end, int contours,
            int maxPoints) throws Bad {
        int firstEndpoint = start + GLYPH_HEADER_BYTES;
        if (contours == 0 && end == firstEndpoint) {
            into.put(id, start, end, -1, 0);
            return false;
        }
        int lengthAt = firstEndpoint + 2 * contours;
        if (lengthAt + 2 > end) {
            throw new Bad("truncated glyph endpoints");
        }
        int prev = -1;
        for (int at = firstEndpoint; at < lengthAt; at += 2) {
            int endpoint = u16(glyf, at);
            if (endpoint <= prev || endpoint >= maxPoints) {
                throw new Bad("glyph contour endpoint");
            }
            prev = endpoint;
        }
        int points = prev + 1;
        int instructions = u16(glyf, lengthAt);
        int flags = lengthAt + 2 + instructions;
        if (flags > end) {
            throw new Bad("truncated glyph instructions");
        }
        int outlineEnd = simpleEnd(glyf, flags, end, points);
        into.put(id, start, outlineEnd, lengthAt, instructions);
        into.shape[id] = FontCompositeGraph.shape(points, contours);
        return instructions != 0;
    }

    private static int simpleEnd(ByteBuffer glyf, int start, int end, int points) throws Bad {
        int at = start;
        int coordinateBytes = 0;
        int remaining = points;
        while (remaining > 0) {
            if (at >= end) {
                throw new Bad("truncated glyph point flags");
            }
            int flags = Byte.toUnsignedInt(glyf.get(at++));
            int run = 1;
            if ((flags & REPEAT) != 0) {
                if (at >= end) {
                    throw new Bad("truncated glyph flag repeat");
                }
                run += Byte.toUnsignedInt(glyf.get(at++));
            }
            if (run > remaining) {
                throw new Bad("glyph flag repeat exceeds point count");
            }
            remaining -= run;
            coordinateBytes += run * coordinateSize(flags);
        }
        if (coordinateBytes > end - at) {
            throw new Bad("truncated glyph coordinates");
        }
        return at + coordinateBytes;
    }

    private static int coordinateSize(int flags) {
        return (int) (COORDINATE_BYTES >>> ((flags & 0x06) << 1 | flags & 0x30) & 0xFL);
    }

    private static boolean composite(Outlines into, int id, ByteBuffer glyf, int start, int end, int glyphCount)
            throws Bad {
        int at = start + GLYPH_HEADER_BYTES;
        long[] parts = new long[4];
        int count = 0;
        int flags;
        boolean hasProgram = false;
        do {
            if (count == FontCompositeGraph.MAX_COMPONENTS_PER_GLYPH || at + 4 > end) {
                throw new Bad("composite glyph component count or header");
            }
            flags = u16(glyf, at);
            int glyph = u16(glyf, at + 2);
            int size = componentSize(flags);
            if (glyph >= glyphCount || at + size > end || !validComponentFlags(flags)) {
                throw new Bad("composite glyph flags, reference or length");
            }
            if (parts.length == count) {
                parts = Arrays.copyOf(parts, count * 2);
            }
            parts[count++] = component(glyf, at, flags, glyph);
            hasProgram |= (flags & INSTRUCTIONS) != 0;
            at += size;
        } while ((flags & MORE) != 0);
        if (hasProgram && (at + 2 > end || u16(glyf, at) > end - at - 2)) {
            throw new Bad("truncated composite glyph instructions");
        }
        into.put(id, start, at, -1, 0);
        into.parts[id] = Arrays.copyOf(parts, count);
        return hasProgram;
    }

    private static long component(ByteBuffer glyf, int at, int flags, int id) {
        if ((flags & XY_ARGS) != 0) {
            return FontCompositeGraph.component(id, -1, -1);
        }
        if ((flags & WORD_ARGS) != 0) {
            return FontCompositeGraph.component(id, u16(glyf, at + 4), u16(glyf, at + 6));
        }
        return FontCompositeGraph.component(id, Byte.toUnsignedInt(glyf.get(at + 4)),
                Byte.toUnsignedInt(glyf.get(at + 5)));
    }

    private static boolean validComponentFlags(int flags) {
        return (flags & RESERVED_COMPONENT_FLAGS) == 0 && (flags & SCALED_OFFSETS) != SCALED_OFFSETS
                && Integer.bitCount(flags & (SCALE | XY_SCALE | MATRIX)) <= 1;
    }

    private static int componentSize(int flags) {
        int base = (flags & WORD_ARGS) != 0 ? 8 : 6;
        return switch (flags & (SCALE | XY_SCALE | MATRIX)) {
            case SCALE -> base + 2;
            case XY_SCALE -> base + 4;
            case MATRIX -> base + 8;
            default -> base;
        };
    }

    private static int padded(int size, boolean shortLoca) {
        return shortLoca ? (size + 1) & ~1 : size;
    }

    private static long location(ByteBuffer loca, int id, boolean shortLoca) {
        return shortLoca ? 2L * u16(loca, id * 2) : Integer.toUnsignedLong(loca.getInt(id * 4));
    }

    private static int u16(ByteBuffer bytes, int at) {
        return Short.toUnsignedInt(bytes.getShort(at));
    }
}
