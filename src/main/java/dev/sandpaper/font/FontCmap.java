package dev.sandpaper.font;

import dev.sandpaper.font.FontSafetyGate.Bad;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

final class FontCmap {
    private static final int MAX_RECORDS = 32;
    private static final int MAX_MAPPINGS = 131_072;
    private static final int FORMAT_BMP = 4;
    private static final int FORMAT_FULL = 12;
    private static final int FORMAT_LAST_RESORT = 13;
    private static final int FORMAT_UVS = 14;
    private static final int BMP_END = 0xFFFF;
    private static final int UNICODE_END = 0x10FFFF;
    private static final int SURROGATE_START = 0xD800;
    private static final int SURROGATE_END = 0xDFFF;
    private static final int RECORD_SIZE = 8;
    private static final int HEADER_SIZE = 4;
    private static final int FORMAT4_FIXED_SIZE = 16;
    private static final int FORMAT12_HEADER_SIZE = 16;
    private static final int GROUP_SIZE = 12;

    private static final class Subtable {
        final int offset;
        final int length;
        final int output;
        final int mappings;
        Subtable(int offset, int length, int output, int mappings) {
            this.offset = offset;
            this.length = length;
            this.output = output;
            this.mappings = mappings;
        }
        int offset() { return offset; }
        int length() { return length; }
        int output() { return output; }
        int mappings() { return mappings; }
    }

    private FontCmap() {
    }

    static byte[] canonical(byte[] font, int offset, int length, int glyphCount, boolean verify) throws Bad {
        ByteBuffer table = ByteBuffer.wrap(font, offset, length).slice().order(ByteOrder.BIG_ENDIAN);
        if (length < HEADER_SIZE || u16(table, 0) != 0) {
            throw new Bad("cmap header");
        }
        int count = u16(table, 2);
        int directoryEnd = HEADER_SIZE + count * RECORD_SIZE;
        if (count == 0 || count > MAX_RECORDS || directoryEnd > length) {
            throw new Bad("cmap record count");
        }
        int[] encodings = new int[count];
        int[] starts = new int[count];
        int[] formats = new int[count];
        int kept = selectRecords(table, count, directoryEnd, verify, encodings, starts, formats);
        Subtable[] subtables = new Subtable[kept];
        int outputSize = parseKept(table, kept, starts, formats, glyphCount, subtables);
        return verify ? null : write(table, encodings, subtables, outputSize);
    }

    private static int selectRecords(ByteBuffer table, int count, int directoryEnd, boolean verify,
            int[] encodings, int[] starts, int[] formats) throws Bad {
        int kept = 0;
        long previous = -1L;
        for (int index = 0; index < count; index++) {
            int record = HEADER_SIZE + index * RECORD_SIZE;
            long encoding = u32(table, record);
            long start = u32(table, record + 4);
            if (encoding <= previous || start < directoryEnd || start > table.limit() - 2) {
                throw new Bad("cmap record order or offset");
            }
            previous = encoding;
            int format = u16(table, (int) start);
            if (format == FORMAT_LAST_RESORT) {
                throw new Bad("unsupported cmap format 13");
            }
            if (unicodeEncoding((int) encoding, format)) {
                encodings[kept] = (int) encoding;
                starts[kept] = (int) start;
                formats[kept] = format;
                kept++;
            } else if (droppableRecord((int) encoding, format)) {
                if (verify) {
                    throw new Bad("unstripped cmap record");
                }
            } else {
                throw new Bad("unsupported Unicode cmap format " + format);
            }
        }
        if (kept == 0) {
            throw new Bad("no supported Unicode cmap subtable");
        }
        return kept;
    }

    private static int parseKept(ByteBuffer table, int kept, int[] starts, int[] formats, int glyphCount,
            Subtable[] subtables) throws Bad {
        int outputSize = HEADER_SIZE + kept * RECORD_SIZE;
        int mappings = 0;
        for (int index = 0; index < kept; index++) {
            Subtable sub = lookup(subtables, index, starts[index]);
            if (sub == null) {
                sub = parse(table, starts[index], formats[index], glyphCount, outputSize);
                refuseOverlap(subtables, index, sub);
                outputSize += (sub.length() + 3) & ~3;
                mappings += sub.mappings();
                if (mappings > MAX_MAPPINGS) {
                    throw new Bad("cmap mapping budget");
                }
            }
            subtables[index] = sub;
        }
        return outputSize;
    }

    private static boolean unicodeEncoding(int encoding, int format) {
        int platform = encoding >>> 16;
        int id = encoding & BMP_END;
        if (format == FORMAT_BMP) {
            return (platform == 0 && id <= 3) || (platform == 3 && id == 1);
        }
        if (format == FORMAT_FULL) {
            return (platform == 0 && id == 4) || (platform == 3 && id == 10);
        }
        return false;
    }

    private static boolean droppableRecord(int encoding, int format) {
        int platform = encoding >>> 16;
        int id = encoding & BMP_END;
        if (platform == 0 && id == 5 && format == FORMAT_UVS) {
            return true;
        }
        return platform != 0 && !(platform == 3 && (id == 1 || id == 10));
    }

    private static Subtable lookup(Subtable[] subtables, int count, int start) {
        for (int i = 0; i < count; i++) {
            if (subtables[i].offset() == start) {
                return subtables[i];
            }
        }
        return null;
    }

    private static void refuseOverlap(Subtable[] subtables, int count, Subtable next) throws Bad {
        for (int i = 0; i < count; i++) {
            Subtable prior = subtables[i];
            if (next.offset() < prior.offset() + prior.length() && prior.offset() < next.offset() + next.length()) {
                throw new Bad("overlapping cmap subtables");
            }
        }
    }

    private static Subtable parse(ByteBuffer table, int start, int format, int glyphCount, int output) throws Bad {
        int header = format == FORMAT_BMP ? FORMAT4_FIXED_SIZE : FORMAT12_HEADER_SIZE;
        if (start > table.limit() - header) {
            throw new Bad("short cmap subtable");
        }
        long length = format == FORMAT_BMP ? u16(table, start + 2) : u32(table, start + 4);
        if (length < header || length > table.limit() - start) {
            throw new Bad("cmap subtable length");
        }
        ByteBuffer sub = table.slice(start, (int) length).order(ByteOrder.BIG_ENDIAN);
        int mappings = format == FORMAT_BMP ? format4(sub, glyphCount) : format12(sub, glyphCount);
        if (mappings == 0) {
            throw new Bad("cmap has no usable mappings");
        }
        return new Subtable(start, (int) length, output, mappings);
    }

    private static int format4(ByteBuffer sub, int glyphCount) throws Bad {
        int segments = format4Segments(sub);
        int doubled = segments * 2;
        int glyphArray = FORMAT4_FIXED_SIZE + 8 * segments;
        int previous = -1;
        int mapped = 0;
        for (int i = 0; i < segments; i++) {
            int end = u16(sub, 14 + 2 * i);
            int start = u16(sub, 16 + doubled + 2 * i);
            if (start <= previous || end < start || hasSurrogates(start, end)) {
                throw new Bad("cmap format 4 segment order or range");
            }
            if (i == segments - 1 && (start != BMP_END || end != BMP_END)) {
                throw new Bad("cmap format 4 missing final segment");
            }
            int delta = u16(sub, 16 + 2 * doubled + 2 * i);
            int rangeAt = 16 + 3 * doubled + 2 * i;
            int idAt = format4IdAt(rangeAt, u16(sub, rangeAt), glyphArray, end - start + 1, sub.limit());
            mapped += countSegment(sub, start, end, delta, idAt, glyphCount);
            previous = end;
        }
        return mapped;
    }

    private static int format4Segments(ByteBuffer sub) throws Bad {
        int doubled = u16(sub, 6);
        int segments = doubled / 2;
        int glyphArray = FORMAT4_FIXED_SIZE + 8 * segments;
        int power = Integer.highestOneBit(segments);
        if (segments == 0 || (doubled & 1) != 0 || (sub.limit() & 1) != 0 || glyphArray > sub.limit()
                || u16(sub, 4) != 0 || u16(sub, 8) != 2 * power
                || u16(sub, 10) != Integer.numberOfTrailingZeros(power)
                || u16(sub, 12) != doubled - 2 * power || u16(sub, 14 + doubled) != 0) {
            throw new Bad("cmap format 4 arrays");
        }
        return segments;
    }

    private static int format4IdAt(int rangeAt, int range, int glyphArray, int span, int limit) throws Bad {
        if (range == 0) {
            return -1;
        }
        int idAt = rangeAt + range;
        if ((range & 1) != 0 || idAt < glyphArray || idAt + 2 * span > limit) {
            throw new Bad("cmap format 4 glyph array offset");
        }
        return idAt;
    }

    private static int countSegment(ByteBuffer sub, int start, int end, int delta, int idAt, int glyphCount)
            throws Bad {
        if (idAt < 0) {
            return countDelta(start, end, delta, glyphCount);
        }
        int mapped = 0;
        for (int code = start; code <= end; code++) {
            int entry = u16(sub, idAt + 2 * (code - start));
            int glyph = entry == 0 ? 0 : (entry + delta) & BMP_END;
            if (glyph >= glyphCount || (code == BMP_END && glyph != 0)) {
                throw new Bad("cmap format 4 glyph index");
            }
            if (glyph != 0) {
                mapped++;
            }
        }
        return mapped;
    }

    // Delta glyphs run consecutively, so the ends decide.
    private static int countDelta(int start, int end, int delta, int glyphCount) throws Bad {
        int first = (start + delta) & BMP_END;
        int last = first + end - start;
        if (Math.min(last, BMP_END) >= glyphCount || (end == BMP_END && ((end + delta) & BMP_END) != 0)) {
            throw new Bad("cmap format 4 glyph index");
        }
        return end - start + 1 - (first == 0 || last > BMP_END ? 1 : 0);
    }

    private static int format12(ByteBuffer sub, int glyphCount) throws Bad {
        long groups = u32(sub, 12);
        if (u16(sub, 2) != 0 || u32(sub, 8) != 0 || groups == 0 || groups > MAX_MAPPINGS
                || FORMAT12_HEADER_SIZE + GROUP_SIZE * groups != sub.limit()) {
            throw new Bad("cmap format 12 groups");
        }
        long previous = -1;
        int mapped = 0;
        for (int i = 0; i < groups; i++) {
            int at = FORMAT12_HEADER_SIZE + GROUP_SIZE * i;
            long start = u32(sub, at);
            long end = u32(sub, at + 4);
            long glyph = u32(sub, at + 8);
            if (start <= previous || end < start || end > UNICODE_END || hasSurrogates(start, end)) {
                throw new Bad("cmap format 12 group order or range");
            }
            long span = end - start;
            if (glyph + span >= glyphCount) {
                throw new Bad("cmap format 12 glyph index");
            }
            mapped += (int) span + (glyph == 0 ? 0 : 1);
            if (mapped > MAX_MAPPINGS) {
                throw new Bad("cmap mapping budget");
            }
            previous = end;
        }
        return mapped;
    }

    private static boolean hasSurrogates(long start, long end) {
        return start <= SURROGATE_END && end >= SURROGATE_START;
    }

    private static byte[] write(ByteBuffer table, int[] encodings, Subtable[] subtables, int size) {
        byte[] bytes = new byte[size];
        ByteBuffer out = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN);
        out.putShort(2, (short) subtables.length);
        int end = HEADER_SIZE + RECORD_SIZE * subtables.length;
        for (int i = 0; i < subtables.length; i++) {
            int record = HEADER_SIZE + i * RECORD_SIZE;
            Subtable sub = subtables[i];
            out.putInt(record, encodings[i]);
            out.putInt(record + 4, sub.output());
            if (sub.output() == end) {
                var source = table.slice(sub.offset(), sub.length());
                out.position(end).put(source);
                end += (sub.length() + 3) & ~3;
            }
        }
        return bytes;
    }

    private static int u16(ByteBuffer bytes, int at) {
        return Short.toUnsignedInt(bytes.getShort(at));
    }

    private static long u32(ByteBuffer bytes, int at) {
        return Integer.toUnsignedLong(bytes.getInt(at));
    }
}
