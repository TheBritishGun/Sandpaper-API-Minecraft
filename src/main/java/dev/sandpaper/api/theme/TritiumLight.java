package dev.sandpaper.api.theme;

public final class TritiumLight {

    public static final int DARK_BELOW = 2;
    public static final int LIT_AT = 14;
    public static final float BODY_DARKEN_MAX = 0.85F;
    public static final double TINT_DARKEN_MAX = 0.72;
    public static final double CHROME_FLOOR = 0.52;
    public static final double CHROME_RANGE = 0.48;
    public static final double TAU_SECONDS = 0.22;

    private static final int MAX_LEVEL = 15;
    private static final int CHANNEL_MASK = 0xFF;
    private static final double CHANNEL_MAX = 255.0;
    private static final int OPAQUE = 0xFF000000;
    private static final double SETTLED = 1.0e-4;

    private float current = 0.0F;
    private boolean primed = false;

    public static float darkness(int lightLevel) {
        if (lightLevel >= LIT_AT) {
            return 0.0F;
        }
        if (lightLevel <= DARK_BELOW) {
            return 1.0F;
        }
        return (float) (LIT_AT - lightLevel) / (LIT_AT - DARK_BELOW);
    }

    public static int clampLevel(int lightLevel) {
        return Math.clamp(lightLevel, 0, MAX_LEVEL);
    }

    public static int body(int argb, float darkness) {
        float clamped = Math.clamp(darkness, 0.0F, 1.0F);
        if (clamped <= 0.0F) {
            return argb;
        }
        float keep = 1.0F - clamped * BODY_DARKEN_MAX;
        int r = Math.round(((argb >> 16) & CHANNEL_MASK) * keep);
        int g = Math.round(((argb >> 8) & CHANNEL_MASK) * keep);
        int b = Math.round((argb & CHANNEL_MASK) * keep);
        return (argb & OPAQUE) | (r << 16) | (g << 8) | b;
    }

    public static double bodyKeep(float darkness) {
        return 1.0 - Math.clamp(darkness, 0.0F, 1.0F) * BODY_DARKEN_MAX;
    }

    public static int tint(float darkness) {
        double clamped = Math.clamp(darkness, 0.0F, 1.0F);
        int level = (int) Math.round(255 * (1.0 - TINT_DARKEN_MAX * clamped));
        return OPAQUE | (level << 16) | (level << 8) | level;
    }

    public static double chromeKeep(float darkness) {
        double ratio = (tint(darkness) & CHANNEL_MASK) / CHANNEL_MAX;
        return CHROME_FLOOR + CHROME_RANGE * ratio;
    }

    public static int chrome(int argb, float darkness) {
        if (Math.clamp(darkness, 0.0F, 1.0F) <= 0.0F) {
            return argb;
        }
        double keep = chromeKeep(darkness);
        int r = (int) Math.round(((argb >> 16) & CHANNEL_MASK) * keep);
        int g = (int) Math.round(((argb >> 8) & CHANNEL_MASK) * keep);
        int b = (int) Math.round((argb & CHANNEL_MASK) * keep);
        return (argb & OPAQUE) | (r << 16) | (g << 8) | b;
    }

    public float update(int lightLevel, double dtSeconds) {
        float target = darkness(clampLevel(lightLevel));
        if (!primed) {
            primed = true;
            current = target;
            return current;
        }
        if (current == target) {
            // At target the mix cannot move the float value.
            return current;
        }
        double dt = Double.isNaN(dtSeconds) ? 0.0 : Math.max(0.0, dtSeconds);
        double mix = 1.0 - Math.exp(-dt / TAU_SECONDS);
        double next = current + (target - current) * mix;
        current = Math.abs(target - next) < SETTLED ? target : (float) next;
        return current;
    }

    public float current() {
        return current;
    }
}
