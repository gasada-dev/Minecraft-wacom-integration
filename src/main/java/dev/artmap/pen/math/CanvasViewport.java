package dev.artmap.pen.math;

/** Converts absolute display coordinates into a square drawing area with room for the hotbar. */
public record CanvasViewport(int width, int height, int left, int top, int size) {
    public static CanvasViewport fit(int width, int height) {
        int topMargin = Math.min(14, height / 8);
        int bottomMargin = Math.min(30, height / 4);
        int areaHeight = height - topMargin - bottomMargin;
        int size = Math.min(width, areaHeight);
        return new CanvasViewport(width, height, (width - size) / 2, topMargin + (areaHeight - size) / 2, size);
    }

    public Point locate(double displayX, double displayY) {
        if (size <= 0) return null;
        double u = (displayX * width - left) / size;
        double v = (displayY * height - top) / size;
        if (u < 0 || u > 1 || v < 0 || v > 1) return null;
        return new Point(u, v);
    }

    public float screenX(Point point) { return (float) (left + point.u * size); }
    public float screenY(Point point) { return (float) (top + point.v * size); }

    public record Point(double u, double v) {}
}
