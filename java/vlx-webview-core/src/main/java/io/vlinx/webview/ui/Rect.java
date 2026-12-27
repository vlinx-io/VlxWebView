package io.vlinx.webview.ui;

/**
 * A rectangle measured in device-independent pixels (DIP), aligned with JxBrowser's
 * {@code com.teamdev.jxbrowser.ui.Rect} using integer coordinates and matching method names.
 *
 * <p><b>Integer coordinates preserve JxBrowser compatibility at the cost of fractional precision.</b>
 * {@code getBoundingClientRect()} in the page returns floating-point values (element positions
 * often include sub-pixel offsets), which are rounded to integers here. When sub-pixel precision
 * is required, query the raw values directly via {@code browser.executeJavaScript}.
 */
public interface Rect {

    public static Rect of(int x, int y, int width, int height) {
        return new RectValue(Point.of(x, y), Size.of(width, height));
    }

    public static Rect of(int width, int height) {
        return new RectValue(Point.empty(), Size.of(width, height));
    }

    public static Rect of(Size size) {
        return new RectValue(Point.empty(), size);
    }

    public static Rect of(Point origin, Size size) {
        return new RectValue(origin, size);
    }

    public static Rect empty() {
        return RectValue.EMPTY;
    }

    default Point origin() { return ((RectValue) this).origin(); }

    default Size size() { return ((RectValue) this).size(); }

    default int x() {
        return origin().x();
    }

    default int y() {
        return origin().y();
    }

    /** Returns the center point of this rectangle. */
    default Point center() {
        return Point.of(x() + width() / 2, y() + height() / 2);
    }

    default int width() {
        return size().width();
    }

    default int height() {
        return size().height();
    }
}

record RectValue(Point origin, Size size) implements Rect {
    static final Rect EMPTY = new RectValue(Point.empty(), Size.empty());

    RectValue {
        java.util.Objects.requireNonNull(origin, "origin");
        java.util.Objects.requireNonNull(size, "size");
    }

    @Override
    public String toString() {
        return "(" + x() + ", " + y() + ") " + width() + "x" + height();
    }
}
