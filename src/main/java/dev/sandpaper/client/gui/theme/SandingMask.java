package dev.sandpaper.client.gui.theme;

import dev.sandpaper.api.theme.WoodOverlay;
import java.io.ByteArrayOutputStream;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Base64;
import java.util.Objects;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

public final class SandingMask implements WoodOverlay {

    public static final int SIZE = 512;
    public static final double GRIT_ALPHA = 0.23;
    public static final double ANGLE_RAD = Math.toRadians(35.73);

    private static final double INNER_STOP = 0.18;
    private static final double MID_STOP = 0.62;
    private static final double MID_KEEP = 0.72;
    private static final int FULL = 255;
    private static final int CHUNK = 4096;
    private static final int BYTES = SIZE * SIZE;
    // Keep the same bound as the settings store.
    static final int MAX_ENCODED_LENGTH = 65_536;
    private static final double EDGE_PAD = 1.0e-6;
    private static final double NARROW_MIN = 1.0e-3;
    private static final double NARROW_MAX = 1.0e6;
    private static final int DIRTY_RING = 128;
    private static final int DIRTY_RING_MASK = DIRTY_RING - 1;
    private static final VarHandle WORDS =
            MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.nativeOrder());
    private static final long LOW_BITS = 0x7F7F7F7F7F7F7F7FL;

    private final byte[] data = new byte[BYTES];
    private final int[] editVersions = new int[DIRTY_RING];
    private final short[] editLeft = new short[DIRTY_RING];
    private final short[] editTop = new short[DIRTY_RING];
    private final short[] editRight = new short[DIRTY_RING];
    private final short[] editBottom = new short[DIRTY_RING];
    private int editCount = 0;
    private int version = 0;
    private int epoch = 0;
    private int covered = 0;
    private int dirtyLeft = SIZE;
    private int dirtyTop = SIZE;
    private int dirtyRight = 0;
    private int dirtyBottom = 0;

    @Override
    public int size() {
        return SIZE;
    }

    @Override
    public int version() {
        return version;
    }

    // Bumps on clear and restore; older sheets are stale.
    int epoch() {
        return epoch;
    }

    byte[] snapshot() {
        return data.clone();
    }

    // Copy of one rect, rows packed with no gap.
    byte[] snapshotRect(int x0, int y0, int x1, int y1) {
        int width = x1 - x0;
        if (width == SIZE) {
            return Arrays.copyOfRange(data, y0 * SIZE, y1 * SIZE);
        }
        byte[] out = new byte[width * (y1 - y0)];
        for (int y = y0; y < y1; y++) {
            System.arraycopy(data, y * SIZE + x0, out, (y - y0) * width, width);
        }
        return out;
    }

    @Override
    public int valueAt(int x, int y) {
        return data[y * SIZE + x] & FULL;
    }

    @Override
    public boolean isClear() {
        return covered == 0;
    }

    public int dirtyLeft() {
        return dirtyLeft;
    }

    public int dirtyTop() {
        return dirtyTop;
    }

    public int dirtyRight() {
        return dirtyRight;
    }

    public int dirtyBottom() {
        return dirtyBottom;
    }

    // Empties the rect. Only the painting backdrop calls it.
    public void clearDirty() {
        dirtyLeft = SIZE;
        dirtyTop = SIZE;
        dirtyRight = 0;
        dirtyBottom = 0;
    }

    private void dirtyAll() {
        dirtyLeft = 0;
        dirtyTop = 0;
        dirtyRight = SIZE;
        dirtyBottom = SIZE;
    }

    private void markDirty(int x0, int y0, int x1, int y1) {
        dirtyLeft = Math.min(dirtyLeft, x0);
        dirtyTop = Math.min(dirtyTop, y0);
        dirtyRight = Math.max(dirtyRight, x1);
        dirtyBottom = Math.max(dirtyBottom, y1);
    }

    private void recordEdit(int x0, int y0, int x1, int y1) {
        int slot = editCount & DIRTY_RING_MASK;
        editVersions[slot] = version;
        editLeft[slot] = (short) x0;
        editTop[slot] = (short) y0;
        editRight[slot] = (short) x1;
        editBottom[slot] = (short) y1;
        editCount++;
    }

    boolean dirtySince(int seenVersion, int[] out) {
        if (seenVersion == version) {
            out[0] = SIZE;
            out[1] = SIZE;
            out[2] = 0;
            out[3] = 0;
            return false;
        }
        int delta = version - seenVersion;
        if (delta <= 0 || delta > DIRTY_RING || delta > editCount) {
            out[0] = 0;
            out[1] = 0;
            out[2] = SIZE;
            out[3] = SIZE;
            return true;
        }
        int x0 = SIZE;
        int y0 = SIZE;
        int x1 = 0;
        int y1 = 0;
        int base = editCount - delta;
        for (int step = 0; step < delta; step++) {
            int slot = (base + step) & DIRTY_RING_MASK;
            if (editVersions[slot] != seenVersion + 1 + step) {
                out[0] = 0;
                out[1] = 0;
                out[2] = SIZE;
                out[3] = SIZE;
                return true;
            }
            x0 = Math.min(x0, editLeft[slot]);
            y0 = Math.min(y0, editTop[slot]);
            x1 = Math.max(x1, editRight[slot]);
            y1 = Math.max(y1, editBottom[slot]);
        }
        out[0] = x0;
        out[1] = y0;
        out[2] = x1;
        out[3] = y1;
        return x1 > x0 && y1 > y0;
    }

    static int countCovered(byte[] bytes) {
        int count = 0;
        int i = 0;
        for (; i <= bytes.length - Long.BYTES; i += Long.BYTES) {
            long word = (long) WORDS.get(bytes, i);
            // High bit per nonzero byte; no carry crosses bytes.
            count += Long.bitCount((((word & LOW_BITS) + LOW_BITS) | word) & ~LOW_BITS);
        }
        for (; i < bytes.length; i++) {
            if (bytes[i] != 0) {
                count++;
            }
        }
        return count;
    }

    public void clear() {
        Arrays.fill(data, (byte) 0);
        version++;
        epoch++;
        covered = 0;
        dirtyAll();
        recordEdit(0, 0, SIZE, SIZE);
    }

    public void stamp(double u, double v, double ru, double rv, double angle, double alpha) {
        // Zero or less alpha never raises cover.
        if (!validRadii(ru, rv) || !Double.isFinite(u + v + angle + alpha) || alpha <= 0.0) {
            return;
        }
        double rx = ru * SIZE;
        double ry = rv * SIZE;
        double cx = u * SIZE;
        double cy = v * SIZE;
        double cos = Math.cos(-angle);
        double sin = Math.sin(-angle);
        // Half extents of the rotated ellipse, padded for rounding.
        double halfX = Math.hypot(rx * cos, ry * sin) + EDGE_PAD;
        double halfY = Math.hypot(rx * sin, ry * cos) + EDGE_PAD;
        int x0 = firstPixel(cx, halfX);
        int x1 = lastPixel(cx, halfX);
        int y0 = firstPixel(cy, halfY);
        int y1 = lastPixel(cy, halfY);
        if (x0 > x1 || y0 > y1) {
            return;
        }
        int left = SIZE;
        int top = SIZE;
        int right = -1;
        int bottom = -1;
        // Row span of the ellipse; extreme radii keep the box.
        boolean narrow = Math.min(rx, ry) >= NARROW_MIN && Math.max(rx, ry) <= NARROW_MAX;
        double spread = (cos / rx) * (cos / rx) + (sin / ry) * (sin / ry);
        double slope = cos * sin * (1.0 / (rx * rx) - 1.0 / (ry * ry)) / spread;
        double shrink = 1.0 / (rx * ry * (rx * ry));
        double invSpread = 1.0 / spread;
        int saturated = saturation(alpha);
        for (int y = y0; y <= y1; y++) {
            double dy = y + 0.5 - cy;
            double dySin = dy * sin;
            double dyCos = dy * cos;
            int from = x0;
            int to = x1;
            if (narrow) {
                double mid = cx - 0.5 + dy * slope;
                // One texel of slack covers rounding.
                double half = Math.sqrt(Math.max(0.0, spread - dy * dy * shrink)) * invSpread + 1.0;
                from = Math.max(x0, (int) Math.floor(mid - half));
                to = Math.min(x1, (int) Math.ceil(mid + half));
            }
            for (int x = from; x <= to; x++) {
                if ((data[y * SIZE + x] & FULL) >= saturated) {
                    continue;
                }
                double dx = x + 0.5 - cx;
                double lx = (dx * cos - dySin) / rx;
                double ly = (dx * sin + dyCos) / ry;
                double squared = lx * lx + ly * ly;
                if (squared < 1.0 && blend(y * SIZE + x, alpha * falloff(Math.sqrt(squared)))) {
                    left = Math.min(left, x);
                    right = Math.max(right, x);
                    top = Math.min(top, y);
                    bottom = Math.max(bottom, y);
                }
            }
        }
        if (right >= 0) {
            version++;
            markDirty(left, top, right + 1, bottom + 1);
            recordEdit(left, top, right + 1, bottom + 1);
        }
    }

    // Lowest cover that no weight up to alpha raises.
    private static int saturation(double alpha) {
        double top = Math.clamp(alpha, 0.0, 1.0);
        int low = FULL;
        while (low > 0 && Math.round(low - 1 + (FULL - (low - 1)) * top) == low - 1) {
            low--;
        }
        return low;
    }

    // First pixel whose centre can lie inside the half extent.
    private static int firstPixel(double center, double half) {
        return Math.clamp((int) Math.ceil(center - half - 0.5), 0, SIZE);
    }

    private static int lastPixel(double center, double half) {
        return Math.clamp((int) Math.floor(center + half - 0.5), -1, SIZE - 1);
    }

    private static boolean validRadii(double ru, double rv) {
        return Double.isFinite(ru) && Double.isFinite(rv) && ru > 0.0 && rv > 0.0;
    }

    public String encode() {
        return isClear() ? "" : compress(data);
    }

    static String encode(byte[] snapshot) {
        return blank(snapshot) ? "" : compress(snapshot);
    }

    private static boolean blank(byte[] bytes) {
        int i = 0;
        for (; i <= bytes.length - Long.BYTES; i += Long.BYTES) {
            if ((long) WORDS.get(bytes, i) != 0L) {
                return false;
            }
        }
        for (; i < bytes.length; i++) {
            if (bytes[i] != 0) {
                return false;
            }
        }
        return true;
    }

    private static String compress(byte[] snapshot) {
        Deflater deflater = new Deflater(Deflater.BEST_COMPRESSION);
        try {
            deflater.setInput(snapshot);
            deflater.finish();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] chunk = new byte[CHUNK];
            while (!deflater.finished()) {
                out.write(chunk, 0, deflater.deflate(chunk));
            }
            return Base64.getEncoder().encodeToString(out.toByteArray());
        } finally {
            deflater.end();
        }
    }

    void restore(byte[] snapshot) {
        restore(snapshot, countCovered(snapshot));
    }

    private void restore(byte[] snapshot, int count) {
        System.arraycopy(snapshot, 0, data, 0, data.length);
        replaced(count);
    }

    private void replaced(int count) {
        version++;
        epoch++;
        covered = count;
        dirtyAll();
        recordEdit(0, 0, SIZE, SIZE);
    }

    public boolean decode(String encoded) {
        if (encoded == null || encoded.isEmpty()) {
            clear();
            return true;
        }
        byte[] restored = decodeBytes(encoded);
        if (restored == null) {
            return false;
        }
        restore(restored);
        return true;
    }

    // Inflate only; safe off thread. Null when empty or bad.
    static byte[] decodeBytes(String encoded) {
        if (encoded == null || encoded.isEmpty() || encoded.length() > MAX_ENCODED_LENGTH) {
            return null;
        }
        return inflate(encoded);
    }

    // A trail decoded and counted off thread.
    record Loaded(byte[] bytes, int covered) {
    }

    // Safe off thread. Null when empty or bad.
    static Loaded load(String encoded) {
        byte[] bytes = decodeBytes(encoded);
        return bytes == null ? null : new Loaded(bytes, countCovered(bytes));
    }

    // Applies a trail decoded off thread; keeps strokes drawn since.
    void adopt(Loaded loaded) {
        if (version == 0) {
            restore(loaded.bytes(), loaded.covered());
            return;
        }
        byte[] saved = loaded.bytes();
        // A short trail must fail before any write.
        Objects.checkFromIndexSize(0, data.length, saved.length);
        replaced(mergeMax(saved));
    }

    // Unsigned byte maximum into data; returns nonzero bytes.
    private int mergeMax(byte[] saved) {
        int count = 0;
        // BYTES is a multiple of 8.
        for (int i = 0; i < data.length; i += Long.BYTES) {
            long merged = maxBytes((long) WORDS.get(data, i), (long) WORDS.get(saved, i));
            WORDS.set(data, i, merged);
            count += Long.bitCount((((merged & LOW_BITS) + LOW_BITS) | merged) & ~LOW_BITS);
        }
        return count;
    }

    private static long maxBytes(long a, long b) {
        // High bit: low 7 bits of a >= b.
        long low = (a | ~LOW_BITS) - (b & LOW_BITS);
        long atLeast = ((a & ~b) | (~(a ^ b) & low)) & ~LOW_BITS;
        long pick = (atLeast >>> 7) * 0xFFL;
        return (a & pick) | (b & ~pick);
    }

    private static byte[] inflate(String encoded) {
        byte[] packed;
        try {
            packed = Base64.getDecoder().decode(encoded);
        } catch (IllegalArgumentException bad) {
            return null;
        }
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(packed);
            byte[] restored = new byte[BYTES];
            int got = 0;
            while (got < restored.length && !inflater.finished()) {
                int n = inflater.inflate(restored, got, restored.length - got);
                if (n == 0) {
                    return null;
                }
                got += n;
            }
            // A full buffer can precede the zlib trailer.
            if (got != restored.length || (!inflater.finished() && inflater.inflate(new byte[1]) != 0)
                    || !inflater.finished() || inflater.getRemaining() != 0) {
                return null;
            }
            return restored;
        } catch (DataFormatException bad) {
            return null;
        } finally {
            inflater.end();
        }
    }

    private boolean blend(int index, double weight) {
        double w = Math.clamp(weight, 0.0, 1.0);
        int old = data[index] & FULL;
        int next = (int) Math.round(old + (FULL - old) * w);
        if (next == old) {
            return false;
        }
        if (old == 0) {
            covered++;
        }
        data[index] = (byte) next;
        return true;
    }

    private static double falloff(double r) {
        if (r < INNER_STOP) {
            return 1.0;
        }
        if (r < MID_STOP) {
            return 1.0 - (1.0 - MID_KEEP) * (r - INNER_STOP) / (MID_STOP - INNER_STOP);
        }
        return MID_KEEP * (1.0 - r) / (1.0 - MID_STOP);
    }
}
