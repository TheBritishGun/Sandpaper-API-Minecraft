package dev.sandpaper.font;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Set;
final class FontTableReader {
    private static final long MAX_FILE_BYTES = FontSafetyGate.maxFileBytes();
    private static final Set<OpenOption> READ_NO_LINKS =
            Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
    private static final int SCRATCH_BYTES = 96;
    private static final int TAG_HEAD = 0x68656164;
    private static final int TAG_OS2 = 0x4f532f32;
    private static final int TAG_MAXP = 0x6d617870;
    private static final int TAG_LOCA = 0x6c6f6361;
    private static final int TAG_GLYF = 0x676c7966;
    private static final int TAG_CMAP = 0x636d6170;
    // Maximum byte size read for font cmap tables.
    static final int MAX_CMAP_READ_BYTES = 2 << 20;
    static final int MAX_TABLES = 256;
    static final int MAX_CMAP_RECORDS = 64;
    static final int MAX_FORMAT4_SEGMENTS = 4096;
    static final int MAX_FORMAT12_GROUPS = 65_536;
    private static final class Table {
        final int offset;
        final int length;
        Table(int offset, int length) {
            this.offset = offset;
            this.length = length;
        }
        int offset() { return offset; }
        int length() { return length; }
    }
    interface Source {
        byte[] read(Path file) throws IOException;
    }
    private FontTableReader() {
    }
    static Float autoSize(Path file) {
        if (file == null) {
            return null;
        }
        try {
            BasicFileAttributes own = Files.readAttributes(file, BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
            if (own.isSymbolicLink() || own.isOther() || !own.isRegularFile()) {
                return null;
            }
            try (FileChannel channel = FileChannel.open(file, READ_NO_LINKS)) {
                long size = channel.size();
                if (size < 12L || size > MAX_FILE_BYTES) {
                    return null;
                }
                return autoSize(channel, size);
            }
        } catch (IOException | RuntimeException | OutOfMemoryError unreadable) {
            return null;
        }
    }
    static Float autoSize(Path file, Source source) {
        try {
            byte[] font = source.read(file);
            return font == null || font.length > MAX_FILE_BYTES ? null : autoSize(font);
        } catch (IOException | RuntimeException | OutOfMemoryError unreadable) {
            return null;
        }
    }
    // Null when over MAX_FILE_BYTES or resized during the read.
    static byte[] readBounded(Path file) throws IOException {
        if (file == null) {
            return null;
        }
        BasicFileAttributes own = Files.readAttributes(file, BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
        if (own.isSymbolicLink() || own.isOther() || !own.isRegularFile()) {
            return null;
        }
        try (FileChannel channel = FileChannel.open(file, READ_NO_LINKS)) {
            long size = channel.size();
            if (size > MAX_FILE_BYTES) {
                return null;
            }
            byte[] font = new byte[(int) size];
            ByteBuffer buffer = ByteBuffer.wrap(font);
            int read = 0;
            while (read >= 0 && buffer.hasRemaining()) {
                read = channel.read(buffer);
            }
            return buffer.hasRemaining() || channel.size() != size ? null : font;
        }
    }
    private static Float autoSize(FileChannel channel, long size) throws IOException {
        byte[] scratch = new byte[SCRATCH_BYTES];
        ByteBuffer buf = ByteBuffer.wrap(scratch);
        if (!readExactAt(channel, buf, 0L, 12)) {
            return null;
        }
        int signature = int32(scratch, 0);
        boolean trueType = signature == 0x00010000 || signature == 0x74727565;
        if (!trueType && signature != 0x4f54544f) {
            return null;
        }
        int tableCount = unsigned16(scratch, 4);
        long recordsEnd = 12L + tableCount * 16L;
        if (tableCount > MAX_TABLES || recordsEnd > size) {
            return null;
        }
        int directoryBytes = tableCount * 16;
        byte[] directory = directoryBytes <= SCRATCH_BYTES ? scratch : new byte[directoryBytes];
        ByteBuffer directoryBuf = directory == scratch ? buf : ByteBuffer.wrap(directory);
        if (!readExactAt(channel, directoryBuf, 12L, directoryBytes)) {
            return null;
        }
        int headOff = -1;
        int headLen = 0;
        int os2Off = -1;
        int os2Len = 0;
        int maxpOff = -1;
        int maxpLen = 0;
        int locaOff = -1;
        int locaLen = 0;
        int glyfOff = -1;
        int glyfLen = 0;
        int cmapOff = -1;
        int cmapLen = 0;
        for (int i = 0; i < tableCount; i++) {
            int record = i * 16;
            int tag = int32(directory, record);
            long offset = unsigned32(directory, record + 8);
            long length = unsigned32(directory, record + 12);
            if (offset > Integer.MAX_VALUE || length > Integer.MAX_VALUE
                    || offset > size || length > size - offset) {
                continue;
            }
            int tableOffset = (int) offset;
            int tableLength = (int) length;
            if (tag == TAG_HEAD) {
                if (headOff < 0) {
                    headOff = tableOffset;
                    headLen = tableLength;
                }
            } else if (tag == TAG_OS2) {
                if (os2Off < 0) {
                    os2Off = tableOffset;
                    os2Len = tableLength;
                }
            } else if (tag == TAG_MAXP) {
                if (maxpOff < 0) {
                    maxpOff = tableOffset;
                    maxpLen = tableLength;
                }
            } else if (tag == TAG_LOCA) {
                if (locaOff < 0) {
                    locaOff = tableOffset;
                    locaLen = tableLength;
                }
            } else if (tag == TAG_GLYF) {
                if (glyfOff < 0) {
                    glyfOff = tableOffset;
                    glyfLen = tableLength;
                }
            } else if (tag == TAG_CMAP) {
                if (cmapOff < 0) {
                    cmapOff = tableOffset;
                    cmapLen = tableLength;
                }
            }
        }
        if (headOff < 0 || headLen < 52 || !readExactAt(channel, buf, headOff, 52)) {
            return null;
        }
        int unitsPerEm = unsigned16(scratch, 18);
        if (unitsPerEm == 0) {
            return null;
        }
        int locaFormat = signed16(scratch, 50);
        int capHeight = 0;
        if (os2Off >= 0 && os2Len >= 90 && readExactAt(channel, buf, os2Off, 90)
                && unsigned16(scratch, 0) >= 2) {
            capHeight = signed16(scratch, 88);
        }
        if (capHeight <= 0 && trueType) {
            capHeight = hHeight(channel, size, scratch, buf, locaFormat, maxpOff, maxpLen,
                    locaOff, locaLen, glyfOff, glyfLen, cmapOff, cmapLen);
        }
        if (capHeight <= 0 || channel.size() != size) {
            return null;
        }
        float computed = 7f * unitsPerEm / capHeight;
        return computed >= FontLibrary.MIN_AUTO_SIZE && computed <= FontLibrary.MAX_AUTO_SIZE
                ? computed : null;
    }
    private static boolean readExactAt(FileChannel channel, ByteBuffer buf, long position,
            int length) throws IOException {
        buf.position(0);
        buf.limit(length);
        long cursor = position;
        while (buf.hasRemaining()) {
            int n = channel.read(buf, cursor);
            if (n < 0) {
                return false;
            }
            cursor += n;
        }
        return true;
    }
    private static int hHeight(FileChannel channel, long size, byte[] scratch, ByteBuffer buf,
            int locaFormat, int maxpOff, int maxpLen, int locaOff, int locaLen, int glyfOff,
            int glyfLen, int cmapOff, int cmapLen) throws IOException {
        if (maxpOff < 0 || maxpLen < 6 || locaOff < 0 || glyfOff < 0 || cmapOff < 0
                || cmapLen < 4 || (locaFormat != 0 && locaFormat != 1)) {
            return 0;
        }
        if (!readExactAt(channel, buf, maxpOff, 6)) {
            return 0;
        }
        int glyphCount = unsigned16(scratch, 4);
        int readLen = Math.min(cmapLen, MAX_CMAP_READ_BYTES);
        byte[] cmap = readLen <= SCRATCH_BYTES ? scratch : new byte[readLen];
        ByteBuffer cmapBuf = cmap == scratch ? buf : ByteBuffer.wrap(cmap);
        if (!readExactAt(channel, cmapBuf, cmapOff, readLen)) {
            return 0;
        }
        int glyph = glyphForH(cmap, 0, readLen);
        if (glyph <= 0 || glyph >= glyphCount) {
            return 0;
        }
        long first;
        long last;
        if (locaFormat == 0) {
            long rel = glyph * 2L;
            if (rel + 4L > locaLen || !readExactAt(channel, buf, locaOff + rel, 4)) {
                return 0;
            }
            first = unsigned16(scratch, 0) * 2L;
            last = unsigned16(scratch, 2) * 2L;
        } else {
            long rel = glyph * 4L;
            if (rel + 8L > locaLen || !readExactAt(channel, buf, locaOff + rel, 8)) {
                return 0;
            }
            first = unsigned32(scratch, 0);
            last = unsigned32(scratch, 4);
        }
        if (first < 0 || last <= first || last > glyfLen || last - first < 10L
                || glyfOff > size || last > size - glyfOff) {
            return 0;
        }
        if (!readExactAt(channel, buf, glyfOff + first, 10)) {
            return 0;
        }
        return signed16(scratch, 8);
    }
    private static Float autoSize(byte[] font) {
        if (font.length < 12) {
            return null;
        }
        int signature = int32(font, 0);
        boolean trueType = signature == 0x00010000 || signature == 0x74727565;
        if (!trueType && signature != 0x4f54544f) {
            return null;
        }
        int tableCount = unsigned16(font, 4);
        long recordsEnd = 12L + tableCount * 16L;
        if (tableCount > MAX_TABLES || recordsEnd > font.length) {
            return null;
        }
        Table head = table(font, tableCount, TAG_HEAD);
        if (head == null || head.length() < 52) {
            return null;
        }
        int unitsPerEm = unsigned16(font, head.offset() + 18);
        if (unitsPerEm == 0) {
            return null;
        }
        int capHeight = capHeight(font, table(font, tableCount, TAG_OS2));
        if (capHeight <= 0 && trueType) {
            capHeight = hHeight(font, tableCount, head);
        }
        if (capHeight <= 0) {
            return null;
        }
        float size = 7f * unitsPerEm / capHeight;
        return size >= FontLibrary.MIN_AUTO_SIZE && size <= FontLibrary.MAX_AUTO_SIZE ? size : null;
    }
    private static int capHeight(byte[] font, Table os2) {
        if (os2 == null || os2.length() < 90 || unsigned16(font, os2.offset()) < 2) {
            return 0;
        }
        return signed16(font, os2.offset() + 88);
    }
    private static int hHeight(byte[] font, int tableCount, Table head) {
        Table maxp = table(font, tableCount, TAG_MAXP);
        Table loca = table(font, tableCount, TAG_LOCA);
        Table glyf = table(font, tableCount, TAG_GLYF);
        Table cmap = table(font, tableCount, TAG_CMAP);
        if (maxp == null || maxp.length() < 6 || loca == null || glyf == null || cmap == null) {
            return 0;
        }
        int glyphCount = unsigned16(font, maxp.offset() + 4);
        int glyph = glyphForH(font, cmap.offset(), cmap.length());
        if (glyph <= 0 || glyph >= glyphCount) {
            return 0;
        }
        int format = signed16(font, head.offset() + 50);
        long first = locaOffset(font, loca, glyph, format);
        long last = locaOffset(font, loca, glyph + 1, format);
        if (first < 0 || last <= first || last > glyf.length()) {
            return 0;
        }
        long glyphStart = glyf.offset() + first;
        long glyphEnd = glyf.offset() + last;
        if (glyphEnd > font.length || glyphEnd - glyphStart < 10) {
            return 0;
        }
        return signed16(font, (int) glyphStart + 8);
    }
    private static long locaOffset(byte[] font, Table loca, int glyph, int format) {
        if (format == 0) {
            long position = loca.offset() + glyph * 2L;
            return position + 2 > (long) loca.offset() + loca.length()
                    ? -1 : unsigned16(font, (int) position) * 2L;
        }
        if (format == 1) {
            long position = loca.offset() + glyph * 4L;
            return position + 4 > (long) loca.offset() + loca.length()
                    ? -1 : unsigned32(font, (int) position);
        }
        return -1;
    }
    private static int glyphForH(byte[] font, int cmapOffset, int cmapLength) {
        if (cmapLength < 4) {
            return 0;
        }
        int records = unsigned16(font, cmapOffset + 2);
        if (records > MAX_CMAP_RECORDS || 4L + records * 8L > cmapLength) {
            return 0;
        }
        int[] scanned = new int[records];
        int scannedCount = 0;
        int cmapEnd = cmapOffset + cmapLength;
        for (int i = 0; i < records; i++) {
            int record = cmapOffset + 4 + i * 8;
            int platform = unsigned16(font, record);
            int encoding = unsigned16(font, record + 2);
            long subtable = cmapOffset + unsigned32(font, record + 4);
            if (platform != 0 && !(platform == 3 && (encoding == 1 || encoding == 10))) {
                continue;
            }
            if (subtable < cmapEnd && subtable <= Integer.MAX_VALUE) {
                int target = (int) subtable;
                boolean seen = false;
                for (int s = 0; s < scannedCount; s++) {
                    if (scanned[s] == target) {
                        seen = true;
                        break;
                    }
                }
                if (seen) {
                    continue;
                }
                scanned[scannedCount++] = target;
                int glyph = glyphForHSubtable(font, target, cmapEnd);
                if (glyph != 0) {
                    return glyph;
                }
            }
        }
        return 0;
    }
    private static int glyphForHSubtable(byte[] font, int start, int limit) {
        if (start + 2 > limit) {
            return 0;
        }
        int format = unsigned16(font, start);
        if (format == 4) {
            return glyphForHFormat4(font, start, limit);
        }
        if (format == 12) {
            return glyphForHFormat12(font, start, limit);
        }
        return 0;
    }
    private static int glyphForHFormat4(byte[] font, int start, int limit) {
        if (start + 8 > limit) {
            return 0;
        }
        int length = unsigned16(font, start + 2);
        int end = start + length;
        int segments = unsigned16(font, start + 6) / 2;
        if (length < 16 || end < start || end > limit || segments == 0
                || segments > MAX_FORMAT4_SEGMENTS || start + 16L + segments * 8L > end) {
            return 0;
        }
        int endCodes = start + 14;
        int startCodes = endCodes + segments * 2 + 2;
        int deltas = startCodes + segments * 2;
        int ranges = deltas + segments * 2;
        for (int i = 0; i < segments; i++) {
            int segmentEnd = unsigned16(font, endCodes + i * 2);
            int segmentStart = unsigned16(font, startCodes + i * 2);
            if (segmentStart > 0x48 || segmentEnd < 0x48) {
                continue;
            }
            int delta = signed16(font, deltas + i * 2);
            int rangeOffset = unsigned16(font, ranges + i * 2);
            if (rangeOffset == 0) {
                return (0x48 + delta) & 0xffff;
            }
            long glyphAddress = ranges + i * 2L + rangeOffset
                    + (0x48 - segmentStart) * 2L;
            if (glyphAddress + 2 > end) {
                return 0;
            }
            int glyph = unsigned16(font, (int) glyphAddress);
            return glyph == 0 ? 0 : (glyph + delta) & 0xffff;
        }
        return 0;
    }
    private static int glyphForHFormat12(byte[] font, int start, int limit) {
        if (start + 16 > limit) {
            return 0;
        }
        long end = start + unsigned32(font, start + 4);
        long groups = unsigned32(font, start + 12);
        if (end > limit || groups > MAX_FORMAT12_GROUPS || start + 16L + groups * 12L > end) {
            return 0;
        }
        for (int i = 0; i < groups; i++) {
            int group = start + 16 + i * 12;
            long first = unsigned32(font, group);
            long last = unsigned32(font, group + 4);
            if (first <= 0x48 && last >= 0x48) {
                long glyph = unsigned32(font, group + 8) + 0x48 - first;
                return glyph > 0 && glyph <= 0xffff ? (int) glyph : 0;
            }
        }
        return 0;
    }
    private static Table table(byte[] font, int count, int wantedTag) {
        for (int i = 0; i < count; i++) {
            int record = 12 + i * 16;
            if (int32(font, record) == wantedTag) {
                long offset = unsigned32(font, record + 8);
                long length = unsigned32(font, record + 12);
                if (offset <= Integer.MAX_VALUE && length <= Integer.MAX_VALUE
                        && offset <= font.length && length <= font.length - offset) {
                    return new Table((int) offset, (int) length);
                }
                return null;
            }
        }
        return null;
    }
    private static int unsigned16(byte[] data, int offset) {
        return ((data[offset] & 0xff) << 8) | (data[offset + 1] & 0xff);
    }
    private static int signed16(byte[] data, int offset) {
        return (short) unsigned16(data, offset);
    }
    private static long unsigned32(byte[] data, int offset) {
        return ((long) (data[offset] & 0xff) << 24)
                | ((long) (data[offset + 1] & 0xff) << 16)
                | ((long) (data[offset + 2] & 0xff) << 8)
                | (data[offset + 3] & 0xffL);
    }
    private static int int32(byte[] data, int offset) {
        return (int) unsigned32(data, offset);
    }
}
