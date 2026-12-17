package dev.sandpaper.client.gui.theme;

import java.util.SplittableRandom;

public final class SandingBlock {

    public enum Release {
        NONE,
        TAP,
        DRAG
    }

    public static final double DEFAULT_X = 337.0;
    public static final double DEFAULT_Y = 344.0;
    public static final double TAP_TRAVEL_PX = 6.0;
    public static final double OMEGA = 24.0;
    public static final double ZETA = 0.42;
    public static final double TAP_IMPULSE = 9.2;
    public static final double BODY_SHIFT_X = -11.0;
    public static final double BODY_SHIFT_Y = 16.0;
    public static final double SCALE_X_GAIN = 0.045;
    public static final double SCALE_Y_LOSS = 0.085;
    public static final double SQUISH_MIN = -0.2;
    public static final double SQUISH_MAX = 1.15;
    public static final int BODY_WIDTH = 673;
    public static final int BODY_HEIGHT = 605;

    public static final double CENTROID_X = 338.8;
    public static final double CENTROID_Y = 294.5;
    public static final double OBB_HALF_W = 325.35;
    public static final double OBB_HALF_H = 160.85;
    public static final double OBB_CORNER_R = 46.0;

    public static final double SHADOW_SQUISH_LOSS = 0.03;
    public static final double TILT_PER_PX = 0.14;
    public static final double TILT_MAX_DEG = 2.8;
    public static final double JITTER_PX = 1.4;
    public static final double FIRST_STAMP_ALPHA = 0.24;
    public static final double HELD_SQUISH = 0.62;
    public static final double DRAG_SQUISH = 0.42;
    public static final double TILT_DECAY_PER_SECOND = 12.0;
    public static final double JITTER_DECAY_PER_SECOND = 18.0;
    public static final double DECAY_FLOOR = 1.0e-4;

    private static final double MAX_STEP_SECONDS = 1.0 / 30.0;
    private static final double HALF = 0.5;
    private static final double ANGLE_COS = Math.cos(-SandingMask.ANGLE_RAD);
    private static final double ANGLE_SIN = Math.sin(-SandingMask.ANGLE_RAD);
    private static final long JITTER_SEED = 0x5A4D5AL;

    private double x = DEFAULT_X;
    private double y = DEFAULT_Y;
    private double squish = 0.0;
    private double squishVelocity = 0.0;
    private boolean pressed = false;
    private boolean dragging = false;
    private double travelPx = 0.0;
    private double pressX = 0.0;
    private double pressY = 0.0;
    private double lastX = 0.0;
    private double lastY = 0.0;
    private boolean crossed = false;
    private double tiltDeg = 0.0;
    private double vibX = 0.0;
    private double vibY = 0.0;
    private final SplittableRandom jitter = new SplittableRandom(JITTER_SEED);

    public double x() {
        return x;
    }

    public double y() {
        return y;
    }

    public void moveTo(double menuX, double menuY) {
        if (Double.isFinite(menuX) && Double.isFinite(menuY)) {
            x = menuX;
            y = menuY;
        }
    }

    public boolean contains(double menuX, double menuY) {
        double lx = menuX - x - CENTROID_X;
        double ly = menuY - y - CENTROID_Y;
        double cos = ANGLE_COS;
        double sin = ANGLE_SIN;
        double u = lx * cos - ly * sin;
        double v = lx * sin + ly * cos;
        double qx = Math.max(0.0, Math.abs(u) - (OBB_HALF_W - OBB_CORNER_R));
        double qy = Math.max(0.0, Math.abs(v) - (OBB_HALF_H - OBB_CORNER_R));
        return qx * qx + qy * qy <= OBB_CORNER_R * OBB_CORNER_R;
    }

    public boolean pressed() {
        return pressed;
    }

    public boolean dragging() {
        return dragging;
    }

    public double travelPx() {
        return travelPx;
    }

    public void pointerDown(double screenX, double screenY) {
        pressed = true;
        dragging = false;
        crossed = false;
        travelPx = 0.0;
        pressX = screenX;
        pressY = screenY;
        lastX = screenX;
        lastY = screenY;
    }

    public double pointerDragged(double screenX, double screenY) {
        if (!pressed) {
            return 0.0;
        }
        double step = Math.hypot(screenX - lastX, screenY - lastY);
        travelPx = Math.hypot(screenX - pressX, screenY - pressY);
        lastX = screenX;
        lastY = screenY;
        if (!dragging && travelPx >= TAP_TRAVEL_PX) {
            dragging = true;
            crossed = true;
        }
        return dragging ? step : 0.0;
    }

    public boolean takeCrossing() {
        boolean was = crossed;
        crossed = false;
        return was;
    }

    public void noteStep(double deltaX) {
        tiltDeg = Math.clamp(deltaX * TILT_PER_PX, -TILT_MAX_DEG, TILT_MAX_DEG);
        vibX = (jitter.nextDouble() - HALF) * JITTER_PX;
        vibY = (jitter.nextDouble() - HALF) * JITTER_PX;
    }

    public double tiltDeg() {
        return tiltDeg;
    }

    public double vibX() {
        return vibX;
    }

    public double vibY() {
        return vibY;
    }

    public double shadowScale() {
        return 1.0 - SHADOW_SQUISH_LOSS * Math.max(0.0, squish);
    }

    public Release pointerUp() {
        if (!pressed) {
            return Release.NONE;
        }
        pressed = false;
        Release release = dragging ? Release.DRAG : Release.TAP;
        if (release == Release.TAP) {
            squishVelocity = Math.max(squishVelocity, TAP_IMPULSE);
        }
        dragging = false;
        return release;
    }

    public void step(double dtSeconds) {
        double dt = Double.isNaN(dtSeconds) ? 0.0 : Math.clamp(dtSeconds, 0.0, MAX_STEP_SECONDS);
        double target = pressed ? (dragging ? DRAG_SQUISH : HELD_SQUISH) : 0.0;
        double acceleration = OMEGA * OMEGA * (target - squish) - 2.0 * ZETA * OMEGA * squishVelocity;
        squishVelocity += acceleration * dt;
        squish = Math.clamp(squish + squishVelocity * dt, SQUISH_MIN, SQUISH_MAX);
        if (!pressed) {
            tiltDeg = decayed(tiltDeg, TILT_DECAY_PER_SECOND, dt);
            vibX = decayed(vibX, JITTER_DECAY_PER_SECOND, dt);
            vibY = decayed(vibY, JITTER_DECAY_PER_SECOND, dt);
        }
    }

    private static double decayed(double value, double perSecond, double dt) {
        if (value == 0.0) {
            return 0.0;
        }
        double next = value * Math.exp(-perSecond * dt);
        return Math.abs(next) < DECAY_FLOOR ? 0.0 : next;
    }

    public double squish() {
        return squish;
    }

    public double bodyShiftX() {
        return BODY_SHIFT_X * squish;
    }

    public double bodyShiftY() {
        return BODY_SHIFT_Y * squish;
    }

    public double bodyScaleX() {
        return 1.0 + SCALE_X_GAIN * squish;
    }

    public double bodyScaleY() {
        return 1.0 - SCALE_Y_LOSS * squish;
    }
}
