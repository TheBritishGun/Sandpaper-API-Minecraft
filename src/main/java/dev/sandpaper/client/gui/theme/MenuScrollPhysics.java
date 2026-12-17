package dev.sandpaper.client.gui.theme;

public final class MenuScrollPhysics {

    private static final double SCROLL_EASE_RATE = 13.5;
    private static final double WHEEL_STEP_PX = 24.0;
    private static final double SNAP_EPSILON = 0.05;
    private static final double MAX_DT = 0.1;
    private static final double JUMP_DURATION_SECONDS = 0.32;
    private static final double JUMP_EASE_RANGE = -Math.expm1(-JUMP_DURATION_SECONDS * SCROLL_EASE_RATE);
    private static final double MAX_SPAN_PROGRESS = 1.25;
    private static final double VISIBLE_ABOVE_TOP = 0.25;
    private static final double VISIBLE_BELOW_BOTTOM = 1.25;

    private double maxScrollPx = 0.0;
    private double targetScrollPx = 0.0;
    private double displayScrollPx = 0.0;
    private double jumpStartPx = 0.0;
    private double jumpElapsedSeconds = JUMP_DURATION_SECONDS;

    public double displayScrollPx() {
        return displayScrollPx;
    }

    public double targetScrollPx() {
        return targetScrollPx;
    }

    public double maxScrollPx() {
        return maxScrollPx;
    }

    public void configureBounds(double maxScroll) {
        maxScrollPx = nonNegativeFinite(maxScroll);
        double boundedTarget = Math.min(targetScrollPx, maxScrollPx);
        if (boundedTarget < targetScrollPx) {
            targetScrollPx = boundedTarget;
            jumpElapsedSeconds = JUMP_DURATION_SECONDS;
        }
    }

    public void onWheel(double wheelDelta) {
        if (!Double.isFinite(wheelDelta) || Math.abs(wheelDelta) <= 0.0) {
            return;
        }
        targetScrollPx = Math.clamp(targetScrollPx - wheelDelta * WHEEL_STEP_PX, 0.0, maxScrollPx);
        jumpElapsedSeconds = JUMP_DURATION_SECONDS;
    }

    public void jumpTo(double scrollPx) {
        double destination = boundScroll(scrollPx);
        if (Math.abs(destination - targetScrollPx) > 0.0 || jumpElapsedSeconds >= JUMP_DURATION_SECONDS) {
            targetScrollPx = destination;
            jumpStartPx = displayScrollPx;
            jumpElapsedSeconds = 0.0;
        }
    }

    public void snapTo(double scrollPx) {
        targetScrollPx = boundScroll(scrollPx);
        displayScrollPx = targetScrollPx;
        jumpElapsedSeconds = JUMP_DURATION_SECONDS;
    }

    public void step(double dtSeconds) {
        if (!Double.isFinite(dtSeconds) || dtSeconds <= 0.0) {
            return;
        }
        double dt = Math.min(dtSeconds, MAX_DT);
        if (jumpElapsedSeconds < JUMP_DURATION_SECONDS) {
            stepJump(dt);
        } else if (displayScrollPx == targetScrollPx) {
            // At rest the ease moves nothing and snaps nothing.
            return;
        } else {
            double delta = targetScrollPx - displayScrollPx;
            double fraction = -Math.expm1(-dt * SCROLL_EASE_RATE);
            displayScrollPx += delta * fraction;
        }
        if (Math.abs(targetScrollPx - displayScrollPx) <= SNAP_EPSILON) {
            displayScrollPx = targetScrollPx;
            jumpElapsedSeconds = JUMP_DURATION_SECONDS;
        }
    }

    public static float heroScrollOffsetY(double displayScrollPx, double spanStartPx, double spanEndPx,
            double previousSpanStartPx, double screenHeight) {
        double height = nonNegativeFinite(screenHeight);
        double scroll = nonNegativeFinite(displayScrollPx);
        double start = nonNegativeFinite(spanStartPx);
        double spanHeight = Math.max(1.0, nonNegativeFinite(spanEndPx) - start);
        double offset;
        if (scroll >= start) {
            offset = -Math.clamp((scroll - start) / spanHeight, 0.0, MAX_SPAN_PROGRESS) * height;
        } else {
            double enterSpan = Double.isFinite(previousSpanStartPx)
                    ? Math.max(1.0, start - nonNegativeFinite(previousSpanStartPx)) : spanHeight;
            offset = Math.clamp((start - scroll) / enterSpan, 0.0, MAX_SPAN_PROGRESS) * height;
        }
        return (float) offset + 0.0F;
    }

    public static boolean isHeroVisible(double anchorY, double scrollOffsetY, double screenHeight) {
        if (!Double.isFinite(anchorY) || !Double.isFinite(scrollOffsetY) || !Double.isFinite(screenHeight)
                || screenHeight <= 0.0) {
            return false;
        }
        boolean canvasOnScreen = Math.abs(scrollOffsetY) < screenHeight;
        boolean anchorNear = anchorY >= -VISIBLE_ABOVE_TOP * screenHeight
                && anchorY <= VISIBLE_BELOW_BOTTOM * screenHeight;
        return canvasOnScreen || anchorNear;
    }

    private void stepJump(double dt) {
        jumpElapsedSeconds = Math.min(jumpElapsedSeconds + dt, JUMP_DURATION_SECONDS);
        double fraction = -Math.expm1(-jumpElapsedSeconds * SCROLL_EASE_RATE) / JUMP_EASE_RANGE;
        displayScrollPx = jumpStartPx + (targetScrollPx - jumpStartPx) * fraction;
        if (jumpElapsedSeconds >= JUMP_DURATION_SECONDS) {
            displayScrollPx = targetScrollPx;
        }
    }

    private double boundScroll(double scrollPx) {
        return Math.min(nonNegativeFinite(scrollPx), maxScrollPx);
    }

    private static double nonNegativeFinite(double value) {
        return Double.isFinite(value) && value > 0.0 ? value : 0.0;
    }
}
