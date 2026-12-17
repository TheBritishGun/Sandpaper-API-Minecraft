package dev.sandpaper.client.gui.theme;

public final class PlankGrid {

    private final double theta;
    private float[] xs = new float[16];
    private float[] ys = new float[16];
    private int count;
    private int draw;
    private int testedCells;
    private boolean baked;
    private int bakedWidth;
    private int bakedHeight;
    private double bakedTile;
    private double bakedScrollOffsetY;

    public PlankGrid(double theta) {
        this.theta = theta;
    }

    public int bake(int width, int height, double tile) {
        return bake(width, height, tile, 0.0);
    }

    public int bake(int width, int height, double tile, double scrollOffsetY) {
        double scroll = Double.isFinite(scrollOffsetY) && scrollOffsetY != 0.0 ? scrollOffsetY : 0.0;
        if (baked && bakedWidth == width && bakedHeight == height
                && Double.compare(bakedTile, tile) == 0
                && Double.compare(bakedScrollOffsetY, scroll) == 0) {
            return count;
        }
        if (width <= 0 || height <= 0 || !Double.isFinite(tile) || tile <= 0.0) {
            count = 0;
            draw = 0;
            testedCells = 0;
            bakedWidth = width;
            bakedHeight = height;
            bakedTile = tile;
            bakedScrollOffsetY = scroll;
            baked = true;
            return 0;
        }
        double cx = width / 2.0;
        double cy = height / 2.0;
        int reach = (int) Math.ceil(Math.hypot(width, height) / 2.0 / tile) + 2;
        int size = (int) Math.ceil(tile) + 1;
        double cos = Math.cos(theta);
        double sin = Math.sin(theta);
        double uCenter = (-scroll * sin) / tile;
        double vCenter = (-scroll * cos) / tile;
        double fracU = uCenter - Math.rint(uCenter);
        double fracV = vCenter - Math.rint(vCenter);
        double halfExtent = Math.ceil(size / 2.0) * (Math.abs(cos) + Math.abs(sin)) + 0.01;
        int capacity = (2 * reach + 1) * (2 * reach + 1);
        if (xs.length < capacity) {
            xs = new float[capacity];
            ys = new float[capacity];
        }
        int found = 0;
        int tested = 0;
        double slopeX = cos * tile;
        double slopeY = sin * tile;
        double padX = Math.max(1.0, width * 1.0e-6);
        double padY = Math.max(1.0, height * 1.0e-6);
        for (int dj = -reach; dj <= reach; dj++) {
            double ly = (dj - fracV) * tile;
            double lySin = ly * sin;
            double lyCos = ly * cos;
            // Column window keeps every cell; the float test still decides.
            int lowColumn = -reach;
            int highColumn = reach;
            if (slopeX != 0.0) {
                double axis = cx - lySin - fracU * slopeX;
                double first = (-halfExtent - padX - axis) / slopeX;
                double last = (width + halfExtent + padX - axis) / slopeX;
                lowColumn = Math.max(lowColumn, (int) Math.floor(Math.min(first, last)));
                highColumn = Math.min(highColumn, (int) Math.ceil(Math.max(first, last)));
            }
            if (slopeY != 0.0) {
                double axis = cy + lyCos - fracU * slopeY;
                double first = (-halfExtent - padY - axis) / slopeY;
                double last = (height + halfExtent + padY - axis) / slopeY;
                lowColumn = Math.max(lowColumn, (int) Math.floor(Math.min(first, last)));
                highColumn = Math.min(highColumn, (int) Math.ceil(Math.max(first, last)));
            }
            if (lowColumn > highColumn) {
                continue;
            }
            tested += highColumn - lowColumn + 1;
            for (int di = lowColumn; di <= highColumn; di++) {
                double lx = (di - fracU) * tile;
                float x = (float) (cx + lx * cos - lySin);
                float y = (float) (cy + lx * sin + lyCos);
                if (x + halfExtent < 0 || x - halfExtent > width
                        || y + halfExtent < 0 || y - halfExtent > height) {
                    continue;
                }
                xs[found] = x;
                ys[found] = y;
                found++;
            }
        }
        count = found;
        testedCells = tested;
        draw = size;
        bakedWidth = width;
        bakedHeight = height;
        bakedTile = tile;
        bakedScrollOffsetY = scroll;
        baked = true;
        return count;
    }

    public int count() {
        return baked ? count : 0;
    }

    public int draw() {
        return draw;
    }

    int testedCells() {
        return testedCells;
    }

    float[] xs() {
        return xs;
    }

    float[] ys() {
        return ys;
    }

    public float x(int index) {
        return xs[index];
    }

    public float y(int index) {
        return ys[index];
    }
}
