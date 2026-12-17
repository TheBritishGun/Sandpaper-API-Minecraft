package dev.sandpaper.font;

import dev.sandpaper.font.FontCompositeGraph.Bounds;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

public final class FontSafetyGate {
    private static final int MAX_FILE_BYTES = 32 * 1024 * 1024;
    private static final int MAX_TABLES = 64;
    private static final int HEADER_SIZE = 12;
    private static final int RECORD_SIZE = 16;
    private static final int HEAD_SIZE = 54;
    private static final int HHEA_SIZE = 36;
    private static final int MAXP_SIZE = 32;
    private static final int CHECKSUM_ADJUSTMENT_AT = 8;
    private static final int FONT_CHECKSUM = 0xB1B0AFBA;
    private static final int SFNT = 0x00010000;
    private static final int APPLE_SFNT = 0x74727565;
    private static final int CMAP = 0;
    private static final int GLYF = 1;
    private static final int HEAD = 2;
    private static final int HHEA = 3;
    private static final int HMTX = 4;
    private static final int LOCA = 5;
    private static final int MAXP = 6;
    private static final String[] KEPT_TABLES = {"cmap", "glyf", "head", "hhea", "hmtx", "loca", "maxp"};
    private static final String[] VARIATION_TABLES = {"fvar", "gvar", "avar", "cvar", "HVAR", "VVAR", "MVAR", "CFF2"};

    public enum Policy {
        STRIP_ALL_BYTECODE
    }

    public enum Verdict {
        OK_STRIPPED, NOT_SFNT, TOO_LARGE, MALFORMED, VARIABLE_FONT
    }

    // Sanitized bytes are null on refusal.
    public record Result(Verdict verdict, String detail, byte[] sanitized) {
        public boolean allowed() {
            return verdict == Verdict.OK_STRIPPED;
        }
    }

    static final class Bad extends Exception {
        private static final long serialVersionUID = 1L;
        private final Verdict verdict;

        Bad(String detail) {
            this(Verdict.MALFORMED, detail);
        }

        Bad(Verdict verdict, String detail) {
            super(detail, null, false, false);
            this.verdict = verdict;
        }
    }

    private static final class Table {
        final int tag;
        final int offset;
        final int length;
        Table(int tag, int offset, int length) {
            this.tag = tag;
            this.offset = offset;
            this.length = length;
        }
        int tag() { return tag; }
        int offset() { return offset; }
        int length() { return length; }
    }

    private static final class Core {
        final Table head;
        final Table hhea;
        final Table hmtx;
        final int metricBytes;
        final Table maxp;
        final int glyphCount;
        final boolean shortLoca;
        Core(Table head, Table hhea, Table hmtx, int metricBytes, Table maxp, int glyphCount, boolean shortLoca) {
            this.head = head;
            this.hhea = hhea;
            this.hmtx = hmtx;
            this.metricBytes = metricBytes;
            this.maxp = maxp;
            this.glyphCount = glyphCount;
            this.shortLoca = shortLoca;
        }
        Table head() { return head; }
        Table hhea() { return hhea; }
        Table hmtx() { return hmtx; }
        int metricBytes() { return metricBytes; }
        Table maxp() { return maxp; }
        int glyphCount() { return glyphCount; }
        boolean shortLoca() { return shortLoca; }
    }

    private final byte[] bytes;
    private final ByteBuffer font;
    private Table[] tables;

    private FontSafetyGate(byte[] bytes) {
        this.bytes = bytes;
        font = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN);
    }

    public static int maxFileBytes() {
        return MAX_FILE_BYTES;
    }

    // A null font or policy is malformed.
    public static Result check(byte[] font, Policy policy) {
        if (font == null || policy != Policy.STRIP_ALL_BYTECODE) {
            return new Result(Verdict.MALFORMED, "missing font or strip policy", null);
        }
        if (font.length > MAX_FILE_BYTES) {
            return new Result(Verdict.TOO_LARGE, "file exceeds the byte limit", null);
        }
        try {
            return new FontSafetyGate(font).sanitize();
        } catch (Bad invalid) {
            return new Result(invalid.verdict, invalid.getMessage(), null);
        } catch (RuntimeException unexpected) {
            return new Result(Verdict.MALFORMED, "reader fault " + unexpected.getClass().getSimpleName(), null);
        } catch (OutOfMemoryError tooBig) {
            return new Result(Verdict.TOO_LARGE, "out of memory while checking the face", null);
        }
    }

    private Result sanitize() throws Bad {
        readDirectory();
        refuseVariations();
        Core core = requireCore();
        Table mapping = require("cmap");
        byte[] cmap = FontCmap.canonical(bytes, mapping.offset(), mapping.length(), core.glyphCount(), false);
        FontGlyphs glyphs = readGlyphs(core, false);
        byte[] canonical = canonical(core, cmap, glyphs);
        new FontSafetyGate(canonical).verifyClean();
        int removed = programCount("fpgm") + programCount("prep") + glyphs.programs();
        return new Result(Verdict.OK_STRIPPED, removed + " hint programs removed", canonical);
    }

    private void verifyClean() throws Bad {
        readDirectory();
        if (tables.length != KEPT_TABLES.length) {
            throw new Bad("sanitized table count");
        }
        Core core = requireCore();
        Table cmap = require("cmap");
        FontCmap.canonical(bytes, cmap.offset(), cmap.length(), core.glyphCount(), true);
        readGlyphs(core, true);
    }

    private void readDirectory() throws Bad {
        if (bytes.length < HEADER_SIZE) {
            throw new Bad(Verdict.NOT_SFNT, "shorter than an sfnt header");
        }
        int signature = font.getInt(0);
        if (signature != SFNT && signature != APPLE_SFNT) {
            throw new Bad(Verdict.NOT_SFNT, "signature " + Integer.toHexString(signature));
        }
        int count = u16(4);
        int directoryEnd = HEADER_SIZE + RECORD_SIZE * count;
        if (count == 0 || count > MAX_TABLES || directoryEnd > bytes.length) {
            throw new Bad("sfnt table count");
        }
        tables = new Table[count];
        for (int i = 0; i < count; i++) {
            int record = HEADER_SIZE + RECORD_SIZE * i;
            int tag = font.getInt(record);
            long start = Integer.toUnsignedLong(font.getInt(record + 8));
            long length = Integer.toUnsignedLong(font.getInt(record + 12));
            if (!printableTag(record) || start < directoryEnd || start > bytes.length
                    || length > bytes.length - start) {
                throw new Bad("invalid table tag or span");
            }
            Table next = new Table(tag, (int) start, (int) length);
            refuseOverlap(next, i);
            tables[i] = next;
        }
    }

    private boolean printableTag(int record) {
        for (int i = 0; i < 4; i++) {
            int value = Byte.toUnsignedInt(bytes[record + i]);
            if (value < 0x20 || value > 0x7E) {
                return false;
            }
        }
        return true;
    }

    private void refuseOverlap(Table next, int count) throws Bad {
        for (int i = 0; i < count; i++) {
            Table prior = tables[i];
            if (prior.tag() == next.tag()) {
                throw new Bad("duplicate sfnt table");
            }
            if (prior.length() > 0 && next.length() > 0 && prior.offset() < next.offset() + next.length()
                    && next.offset() < prior.offset() + prior.length()) {
                throw new Bad("overlapping sfnt tables");
            }
        }
    }

    private void refuseVariations() throws Bad {
        for (String name : VARIATION_TABLES) {
            if (find(name) != null) {
                throw new Bad(Verdict.VARIABLE_FONT, "table " + name);
            }
        }
    }

    private Core requireCore() throws Bad {
        Table head = require("head");
        Table hhea = require("hhea");
        Table maxp = require("maxp");
        validateHead(head);
        if (hhea.length() < HHEA_SIZE || font.getInt(hhea.offset()) != SFNT || u16(hhea.offset() + 32) != 0) {
            throw new Bad("invalid hhea");
        }
        if (maxp.length() < MAXP_SIZE || font.getInt(maxp.offset()) != SFNT) {
            throw new Bad("invalid TrueType maxp");
        }
        int glyphCount = u16(maxp.offset() + FontGlyphs.GLYPH_COUNT_AT);
        int metrics = u16(hhea.offset() + 34);
        Table hmtx = require("hmtx");
        int metricBytes = 4 * metrics + 2 * (glyphCount - metrics);
        if (metrics == 0 || metrics > glyphCount || hmtx.length() < metricBytes) {
            throw new Bad("hmtx does not match hhea and maxp");
        }
        return new Core(head, hhea, hmtx, metricBytes, maxp, glyphCount, u16(head.offset() + 50) == 0);
    }

    private void validateHead(Table head) throws Bad {
        int at = head.offset();
        if (head.length() < HEAD_SIZE || font.getInt(at) != SFNT || font.getInt(at + 12) != 0x5F0F3CF5
                || u16(at + 18) < 16 || u16(at + 18) > 16384 || u16(at + 50) > 1 || u16(at + 52) != 0) {
            throw new Bad("invalid head");
        }
    }

    private FontGlyphs readGlyphs(Core core, boolean verify) throws Bad {
        return FontGlyphs.read(slice(require("glyf")), slice(require("loca")), slice(core.maxp()),
                core.shortLoca(), verify);
    }

    private byte[] canonical(Core core, byte[] cmap, FontGlyphs glyphs) throws Bad {
        int[] lengths = {cmap.length, glyphs.glyfLength(), HEAD_SIZE, HHEA_SIZE, core.metricBytes(),
                glyphs.locaLength(), MAXP_SIZE};
        int[] locations = new int[KEPT_TABLES.length];
        int size = HEADER_SIZE + RECORD_SIZE * KEPT_TABLES.length;
        for (int i = 0; i < lengths.length; i++) {
            locations[i] = size;
            int padded = (lengths[i] + 3) & ~3;
            if (padded > MAX_FILE_BYTES - size) {
                throw new Bad(Verdict.TOO_LARGE, "canonical face exceeds the byte limit");
            }
            size += padded;
        }
        ByteBuffer out = ByteBuffer.allocate(size).order(ByteOrder.BIG_ENDIAN);
        out.position(locations[CMAP]).put(cmap);
        glyphs.write(out, locations[GLYF], locations[LOCA]);
        copy(out, locations[HEAD], core.head(), HEAD_SIZE);
        copy(out, locations[HHEA], core.hhea(), HHEA_SIZE);
        copy(out, locations[HMTX], core.hmtx(), core.metricBytes());
        copy(out, locations[MAXP], core.maxp(), MAXP_SIZE);
        int adjust = locations[HEAD] + CHECKSUM_ADJUSTMENT_AT;
        out.putInt(adjust, 0);
        writeMaxp(out, locations[MAXP], glyphs.bounds());
        writeDirectory(out, locations, lengths);
        out.putInt(adjust, FONT_CHECKSUM - checksum(out, 0, size));
        return out.array();
    }

    private static void writeMaxp(ByteBuffer out, int at, Bounds bounds) {
        out.putShort(at + FontGlyphs.MAX_POINTS_AT, (short) bounds.simplePoints());
        out.putShort(at + FontGlyphs.MAX_CONTOURS_AT, (short) bounds.simpleContours());
        out.putShort(at + 10, (short) bounds.compositePoints());
        out.putShort(at + 12, (short) bounds.compositeContours());
        out.putShort(at + 14, (short) 1);
        for (int field = 16; field < 28; field += 2) {
            out.putShort(at + field, (short) 0);
        }
        out.putShort(at + 28, (short) bounds.components());
        out.putShort(at + 30, (short) bounds.depth());
    }

    private static void writeDirectory(ByteBuffer out, int[] locations, int[] lengths) {
        int count = lengths.length;
        int power = Integer.highestOneBit(count);
        int search = power * RECORD_SIZE;
        out.putInt(0, SFNT);
        out.putShort(4, (short) count);
        out.putShort(6, (short) search);
        out.putShort(8, (short) Integer.numberOfTrailingZeros(power));
        out.putShort(10, (short) (count * RECORD_SIZE - search));
        for (int i = 0; i < count; i++) {
            int record = HEADER_SIZE + RECORD_SIZE * i;
            int padded = (lengths[i] + 3) & ~3;
            out.putInt(record, tag(KEPT_TABLES[i]));
            out.putInt(record + 4, checksum(out, locations[i], padded));
            out.putInt(record + 8, locations[i]);
            out.putInt(record + 12, lengths[i]);
        }
    }

    private static int checksum(ByteBuffer bytes, int start, int length) {
        int sum = 0;
        int end = start + length;
        for (int at = start; at < end; at += 4) {
            sum += bytes.getInt(at);
        }
        return sum;
    }

    private void copy(ByteBuffer to, int at, Table from, int length) {
        to.position(at).put(font.slice(from.offset(), length));
    }

    private ByteBuffer slice(Table table) {
        return font.slice(table.offset(), table.length()).order(ByteOrder.BIG_ENDIAN);
    }

    private Table require(String name) throws Bad {
        Table table = find(name);
        if (table == null) {
            throw new Bad("missing " + name);
        }
        return table;
    }

    private Table find(String name) {
        int tag = tag(name);
        for (Table table : tables) {
            if (table.tag() == tag) {
                return table;
            }
        }
        return null;
    }

    private static int tag(String name) {
        byte[] tag = name.getBytes(StandardCharsets.UTF_8);
        return ByteBuffer.wrap(tag).order(ByteOrder.BIG_ENDIAN).getInt();
    }

    private int programCount(String name) {
        Table table = find(name);
        return table == null || table.length() == 0 ? 0 : 1;
    }

    private int u16(int at) {
        return Short.toUnsignedInt(font.getShort(at));
    }
}
