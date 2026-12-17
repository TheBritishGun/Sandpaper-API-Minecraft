package dev.sandpaper.api.theme;

import net.minecraft.resources.Identifier;

public interface ThemeSurface {
    void fill(int x0, int y0, int x1, int y1, int argb);

    void gradient(int x0, int y0, int x1, int y1, int topArgb, int bottomArgb);

    void text(String text, int x, int y, int argb, boolean shadow);

    int textWidth(String text);

    int lineHeight();

    boolean blitRegion(Identifier tex, int x, int y, int drawW, int drawH, float u, float v,
            int regionW, int regionH, int texW, int texH, int tintArgb);

    // Repeat wrap is off unless a surface proves it.
    default boolean blitRepeat(Identifier tex, int x, int y, int drawW, int drawH, float u, float v,
            int regionW, int regionH, int texW, int texH, int tintArgb) {
        return false;
    }

    boolean blitRotated(Identifier tex, float centerX, float centerY, int drawW, int drawH,
            float radians, int texW, int texH, int tintArgb);

    default boolean blitRotatedBatch(Identifier tex, float[] xs, float[] ys, int count, int drawW,
            int drawH, float radians, int texW, int texH, int tintArgb) {
        boolean any = false;
        for (int index = 0; index < count; index++) {
            any |= blitRotated(tex, xs[index], ys[index], drawW, drawH, radians, texW, texH,
                    tintArgb);
        }
        return any;
    }

    void clip(int x0, int y0, int x1, int y1);

    void unclip();

    int width();

    int height();
}
