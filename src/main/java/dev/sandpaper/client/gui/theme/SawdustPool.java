package dev.sandpaper.client.gui.theme;

import dev.sandpaper.api.theme.ThemeSurface;
import java.util.SplittableRandom;

public final class SawdustPool {

    public static final int CAPACITY = 180;
    public static final int MAX_EMIT = 5;
    public static final double EMIT_DIVISOR = 18.0;
    public static final double DAMPING = 3.2;
    public static final double FALL = 28.0;
    public static final double MAX_STEP_SECONDS = 1.0 / 30.0;

    private static final double SPEED_MIN = 24.0;
    private static final double SPEED_SPAN = 68.0;
    private static final double SPREAD = 90.0;
    private static final double LIFT = 10.0;
    private static final double RADIUS_MIN = 1.6;
    private static final double RADIUS_SPAN = 2.6;
    private static final double LIFE_MIN = 0.45;
    private static final double LIFE_SPAN = 0.45;
    private static final double FADE_WINDOW = 0.5;
    private static final double ALPHA_MAX = 0.72;
    private static final double HALF = 0.5;
    private static final int ALPHA_SHIFT = 24;
    private static final int RED_SHIFT = 16;
    private static final int GREEN_SHIFT = 8;
    private static final int OPAQUE = 255;
    private static final long SEED = 0x5AD057L;

    private final double[] posX = new double[CAPACITY];
    private final double[] posY = new double[CAPACITY];
    private final double[] velX = new double[CAPACITY];
    private final double[] velY = new double[CAPACITY];
    private final double[] radius = new double[CAPACITY];
    private final double[] life = new double[CAPACITY];
    private final SplittableRandom random = new SplittableRandom(SEED);
    private int live = 0;

    public int live() {
        return live;
    }

    public static int emitCount(double stepLength) {
        return (int) Math.min(MAX_EMIT, Math.max(0.0, Math.ceil(stepLength / EMIT_DIVISOR)));
    }

    public int emit(double screenX, double screenY, int count, double menuScale, boolean still) {
        if (still || !Double.isFinite(screenX + screenY + menuScale)) {
            return 0;
        }
        int added = 0;
        while (added < count && live < CAPACITY) {
            double angle = random.nextDouble() * Math.PI * 2.0;
            double speed = (SPEED_MIN + random.nextDouble() * SPEED_SPAN) * menuScale;
            posX[live] = screenX + (random.nextDouble() - HALF) * SPREAD * menuScale;
            posY[live] = screenY + (random.nextDouble() - HALF) * SPREAD * menuScale;
            velX[live] = Math.cos(angle) * speed;
            velY[live] = Math.sin(angle) * speed - LIFT * menuScale;
            radius[live] = (RADIUS_MIN + random.nextDouble() * RADIUS_SPAN) * menuScale;
            life[live] = LIFE_MIN + random.nextDouble() * LIFE_SPAN;
            live++;
            added++;
        }
        return added;
    }

    public void step(double dtSeconds, double menuScale) {
        double dt = Double.isNaN(dtSeconds) ? 0.0 : Math.clamp(dtSeconds, 0.0, MAX_STEP_SECONDS);
        if (live == 0) {
            return;
        }
        double damp = Math.exp(-DAMPING * dt);
        double gravity = FALL * menuScale * dt;
        int kept = 0;
        // Until the first death every slot stays in place.
        for (; kept < live; kept++) {
            double left = life[kept] - dt;
            if (!(left > 0.0)) {
                break;
            }
            posX[kept] = posX[kept] + velX[kept] * damp * dt;
            velX[kept] = velX[kept] * damp;
            velY[kept] = velY[kept] * damp + gravity;
            posY[kept] = posY[kept] + velY[kept] * dt;
            life[kept] = left;
        }
        for (int index = kept + 1; index < live; index++) {
            double left = life[index] - dt;
            if (left > 0.0) {
                posX[kept] = posX[index] + velX[index] * damp * dt;
                velX[kept] = velX[index] * damp;
                velY[kept] = velY[index] * damp + gravity;
                posY[kept] = posY[index] + velY[kept] * dt;
                radius[kept] = radius[index];
                life[kept] = left;
                kept++;
            }
        }
        live = kept;
    }

    public void paint(ThemeSurface surface, int red, int green, int blue, float blend) {
        float clamped = Math.clamp(blend, 0.0F, 1.0F);
        for (int index = 0; index < live; index++) {
            double fade = Math.clamp(life[index] / FADE_WINDOW, 0.0, 1.0) * ALPHA_MAX * clamped;
            int alpha = (int) Math.round(OPAQUE * fade);
            if (alpha > 0) {
                int half = Math.max(1, (int) Math.round(radius[index]));
                int cx = (int) Math.round(posX[index]);
                int cy = (int) Math.round(posY[index]);
                int argb = (alpha << ALPHA_SHIFT) | (red << RED_SHIFT) | (green << GREEN_SHIFT) | blue;
                surface.fill(cx - half, cy - half, cx + half, cy + half, argb);
            }
        }
    }

    public void clear() {
        live = 0;
    }
}
