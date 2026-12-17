package dev.sandpaper.client.gui.theme;

import dev.sandpaper.api.theme.WoodOverlay;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;

public final class SandedOverlay {

    public static final int PLANK_TEXELS = 16;
    public static final double TEXEL_SCREEN_PX = 8.0;
    // Smaller rects cost less without a palette.
    private static final int PALETTE_MIN = 16384;

    @FunctionalInterface
    interface PixelSink {
        void set(int x, int y, int argb);
    }

    private final int[] birch;
    private final int texels;
    private final byte[] table;

    public SandedOverlay(int[] birch, int texels) {
        this.birch = birch;
        this.texels = texels;
        this.table = SandedTable.forTexels(texels);
    }

    // One sheet pixel colour. Zero cover gives zero.
    public int argb(int x, int y, int cover) {
        if (cover <= 0) {
            return 0;
        }
        boolean inside = table != null && x >= 0 && y >= 0 && x < texels && y < texels;
        int slot = inside ? table[y * texels + x] & 0xFF : SandedTable.slot(x, y, texels);
        return (cover << 24) | (birch[slot] & 0x00FFFFFF);
    }

    public void compose(int[] out, WoodOverlay mask, int x0, int y0, int x1, int y1) {
        write((x, y, argb) -> {
            out[y * texels + x] = argb;
        }, mask, x0, y0, x1, y1);
    }

    // Image byte order: red and blue trade places.
    private static int swap(int argb) {
        return Integer.reverseBytes(Integer.rotateLeft(argb, 8));
    }

    private int texel(int x, int y, int cover) {
        return swap(argb(x, y, cover));
    }

    // Image-order birch for a large rect, else null.
    private int[] palette(int width, int height) {
        int size = PLANK_TEXELS * PLANK_TEXELS;
        if (birch.length < size || (long) width * height < PALETTE_MIN) {
            return null;
        }
        int[] out = new int[size];
        for (int i = 0; i < size; i++) {
            out[i] = swap(birch[i] & 0x00FFFFFF);
        }
        return out;
    }

    private int texel(int[] colours, int x, int y, int cover) {
        if (cover <= 0) {
            return 0;
        }
        boolean inside = table != null && x >= 0 && y >= 0 && x < texels && y < texels;
        int slot = inside ? table[y * texels + x] & 0xFF : SandedTable.slot(x, y, texels);
        return (cover << 24) | colours[slot];
    }

    // Rect sheet in image byte order; safe off thread.
    void nativeSheet(byte[] cover, int x0, int y0, int x1, int y1, ByteBuffer out) {
        int width = x1 - x0;
        IntBuffer sheet = out.clear().order(ByteOrder.nativeOrder()).asIntBuffer();
        int[] row = new int[width];
        int[] colours = palette(width, y1 - y0);
        for (int y = y0; y < y1; y++) {
            int at = (y - y0) * width;
            if (colours != null) {
                for (int x = 0; x < width; x++) {
                    row[x] = texel(colours, x0 + x, y, cover[at + x] & 0xFF);
                }
            } else {
                for (int x = 0; x < width; x++) {
                    row[x] = texel(x0 + x, y, cover[at + x] & 0xFF);
                }
            }
            sheet.put(at, row);
        }
        out.limit(width * (y1 - y0) * 4);
    }

    // Same texels, one bulk row put into image memory.
    void writeRows(IntBuffer image, int stride, WoodOverlay mask, int x0, int y0, int x1, int y1) {
        int[] row = new int[x1 - x0];
        int[] colours = palette(x1 - x0, y1 - y0);
        for (int y = y0; y < y1; y++) {
            if (colours != null) {
                for (int x = x0; x < x1; x++) {
                    row[x - x0] = texel(colours, x, y, mask.valueAt(x, y));
                }
            } else {
                for (int x = x0; x < x1; x++) {
                    row[x - x0] = texel(x, y, mask.valueAt(x, y));
                }
            }
            image.put(y * stride + x0, row);
        }
    }

    public static int plankTexel(double coordinate) {
        int index = (int) ((coordinate - Math.floor(coordinate)) * PLANK_TEXELS);
        return Math.clamp(index, 0, PLANK_TEXELS - 1);
    }

    void write(PixelSink sink, WoodOverlay mask, int x0, int y0, int x1, int y1) {
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++) {
                sink.set(x, y, argb(x, y, mask.valueAt(x, y)));
            }
        }
    }
}
