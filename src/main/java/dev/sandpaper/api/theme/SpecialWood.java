package dev.sandpaper.api.theme;

public final class SpecialWood {

    public static final double SIDE = 2078.0;
    public static final double SIZE = 2675.0;
    public static final double CENTER = 1337.0;
    public static final double THETA = Math.toRadians(20.36);
    public static final double MENU_WIDTH = 1098.0;
    public static final double MENU_HEIGHT = 1440.0;

    public static final Region SEARCH_SOURCE = new Region(524, 8, 557, 47);
    public static final Region TABS_SOURCE = new Region(9, 65, 233, 1205);
    public static final Region SETTINGS_SOURCE = new Region(266, 62, 815, 1207);
    public static final Region FOOTER_SOURCE = new Region(5, 1290, 1074, 132);

    private static final double SIDE_MARGIN = 0.985;
    private static final double OVERSCAN = 1.01;
    private static final double THETA_COS = Math.cos(THETA);
    private static final double THETA_SIN = Math.sin(THETA);
    private static final double MIN_MENU_SCALE = 0.1;
    private static final double KEEP_BEFORE = 0.55;
    private static final double KEEP_AFTER = 0.45;

    public record Region(int x, int y, int w, int h) {
        public int right() {
            return x + w;
        }

        public int bottom() {
            return y + h;
        }

        public boolean contains(int px, int py) {
            return px >= x && px < x + w && py >= y && py < y + h;
        }

        public boolean containsRegion(Region inner) {
            return inner.x >= x && inner.y >= y && inner.right() <= right() && inner.bottom() <= bottom();
        }
    }

    private SpecialWood() {
    }

    public static double scale(double screenW, double screenH) {
        double c = THETA_COS;
        double s = THETA_SIN;
        double need = Math.max(screenW * c + screenH * s, screenW * s + screenH * c);
        return need / (SIDE * SIDE_MARGIN) * OVERSCAN;
    }

    public static double originX(double screenW, double woodScale) {
        return screenW / 2.0 - CENTER * woodScale;
    }

    public static double originY(double screenH, double woodScale) {
        return screenH / 2.0 - CENTER * woodScale;
    }

    public static double originY(double screenH, double woodScale, double scrollOffsetY) {
        return originY(screenH, woodScale) + (Double.isFinite(scrollOffsetY) ? scrollOffsetY : 0.0);
    }

    public static double sheetSize(double woodScale) {
        return SIZE * woodScale;
    }

    public static double u(double screenX, double screenW, double woodScale) {
        return (screenX - originX(screenW, woodScale)) / sheetSize(woodScale);
    }

    public static double v(double screenY, double screenH, double woodScale) {
        return (screenY - originY(screenH, woodScale)) / sheetSize(woodScale);
    }

    public static double v(double screenY, double screenH, double woodScale, double scrollOffsetY) {
        return (screenY - originY(screenH, woodScale, scrollOffsetY)) / sheetSize(woodScale);
    }

    public static boolean coversScreen(double screenW, double screenH) {
        double ws = scale(screenW, screenH);
        double half = SIDE * ws / 2.0;
        double c = THETA_COS;
        double s = THETA_SIN;
        double hw = screenW / 2.0;
        double hh = screenH / 2.0;
        return hw * c + hh * s <= half && hw * s + hh * c <= half;
    }

    public static double menuScale(double screenW, double screenH) {
        return Math.min(screenH / MENU_HEIGHT, screenW / MENU_WIDTH);
    }

    public static double menuLeft(double screenW, double menuScale) {
        return (screenW - MENU_WIDTH * menuScale) / 2.0;
    }

    public static double menuTop(double screenH, double menuScale) {
        return (screenH - MENU_HEIGHT * menuScale) / 2.0;
    }

    public static Region place(Region source, double screenW, double screenH) {
        double k = menuScale(screenW, screenH);
        double left = menuLeft(screenW, k);
        double top = menuTop(screenH, k);
        int x0 = (int) Math.round(left + source.x() * k);
        int y0 = (int) Math.round(top + source.y() * k);
        int x1 = (int) Math.round(left + source.right() * k);
        int y1 = (int) Math.round(top + source.bottom() * k);
        return new Region(x0, y0, x1 - x0, y1 - y0);
    }

    public static double clampBlockX(double blockX, double screenW, double screenH, double bodyW) {
        double k = Math.max(MIN_MENU_SCALE, menuScale(screenW, screenH));
        double left = menuLeft(screenW, k);
        double min = -left / k - bodyW * KEEP_BEFORE;
        double max = (screenW - left) / k - bodyW * KEEP_AFTER;
        return Math.clamp(blockX, min, max);
    }

    public static double clampBlockY(double blockY, double screenW, double screenH, double bodyH) {
        return clampBlockY(blockY, screenW, screenH, bodyH, 0.0);
    }

    // Travel follows the scrolled view, then stays on the sheet.
    public static double clampBlockY(double blockY, double screenW, double screenH, double bodyH,
            double scrollOffsetY) {
        double scroll = Double.isFinite(scrollOffsetY) ? scrollOffsetY : 0.0;
        double k = Math.max(MIN_MENU_SCALE, menuScale(screenW, screenH));
        double top = menuTop(screenH, k);
        double viewMin = -(top + scroll) / k - bodyH * KEEP_BEFORE;
        double viewMax = (screenH - top - scroll) / k - bodyH * KEEP_AFTER;
        double clamped = Math.clamp(blockY, Math.min(viewMin, viewMax), Math.max(viewMin, viewMax));
        if (scroll == 0.0) {
            return clamped;
        }
        double ws = scale(screenW, screenH);
        double sheetMin = (originY(screenH, ws) - top) / k - bodyH * 0.5;
        double sheetMax = (originY(screenH, ws) + sheetSize(ws) - top) / k - bodyH * 0.5;
        return Math.clamp(clamped, Math.min(sheetMin, sheetMax), Math.max(sheetMin, sheetMax));
    }
}
