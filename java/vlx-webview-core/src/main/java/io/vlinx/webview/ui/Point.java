package io.vlinx.webview.ui;

/**
 * A 2D point measured in device-independent pixels (DIP).
 *
 * <p>Aligned with JxBrowser's {@code com.teamdev.jxbrowser.ui.Point} with matching method names
 * for drop-in compatibility.
 */
public interface Point {

    public static Point of(int x, int y) {
        return new PointValue(x, y);
    }

    /** Returns the origin {@code (0, 0)}. */
    public static Point empty() {
        return PointValue.EMPTY;
    }

    default int x() { return ((PointValue) this).x(); }

    default int y() { return ((PointValue) this).y(); }
}

record PointValue(int x, int y) implements Point {
    static final Point EMPTY = new PointValue(0, 0);

    @Override
    public String toString() {
        return "(" + x + ", " + y + ")";
    }
}
