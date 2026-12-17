package dev.sandpaper.client.gui.theme;

import dev.sandpaper.api.theme.SpecialWood;

// One byte per sheet texel: its birch slot (256 KB).
final class SandedTable {

    static final int MAX_TEXELS = 1024;
    private static final double TILE = SandedOverlay.PLANK_TEXELS * SandedOverlay.TEXEL_SCREEN_PX;
    private static final double COS = Math.cos(-SpecialWood.THETA);
    private static final double SIN = Math.sin(-SpecialWood.THETA);
    private static volatile Table held;

    private static final class Table {
        final int texels;
        final byte[] slots;
        Table(int texels, byte[] slots) {
            this.texels = texels;
            this.slots = slots;
        }
        int texels() { return texels; }
        byte[] slots() { return slots; }
    }

    private SandedTable() {
    }

    // The birch slot of one texel. Also the table builder.
    static int slot(int x, int y, int texels) {
        double rx = (x + 0.5) / texels * SpecialWood.SIZE - SpecialWood.CENTER;
        double ry = (y + 0.5) / texels * SpecialWood.SIZE - SpecialWood.CENTER;
        double tx = (rx * COS - ry * SIN) / TILE + 0.5;
        double ty = (rx * SIN + ry * COS) / TILE + 0.5;
        return SandedOverlay.plankTexel(ty) * SandedOverlay.PLANK_TEXELS + SandedOverlay.plankTexel(tx);
    }

    // Null when the sheet is too big to table.
    static byte[] forTexels(int texels) {
        if (texels <= 0 || texels > MAX_TEXELS) {
            return null;
        }
        Table table = held;
        // Lock free: a double build beats a wait.
        if (table == null || table.texels != texels) {
            byte[] built = new byte[texels * texels];
            for (int y = 0; y < texels; y++) {
                for (int x = 0; x < texels; x++) {
                    built[y * texels + x] = (byte) slot(x, y, texels);
                }
            }
            table = new Table(texels, built);
            held = table;
        }
        return table.slots;
    }
}
