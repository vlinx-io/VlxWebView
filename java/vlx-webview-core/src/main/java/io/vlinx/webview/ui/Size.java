package io.vlinx.webview.ui;

/**
 * A 2D dimension measured in device-independent pixels (DIP), aligned with JxBrowser's
 * {@code com.teamdev.jxbrowser.ui.Size}.
 */
public interface Size {

    public static Size of(int width, int height) {
        return new SizeValue(width, height);
    }

    public static Size empty() {
        return SizeValue.EMPTY;
    }

    default int width() { return ((SizeValue) this).width(); }

    default int height() { return ((SizeValue) this).height(); }

    /** Returns {@code true} only when both width and height are zero ({@code 0x0}); a single zero dimension is not empty. */
    default boolean isEmpty() { return width() == 0 && height() == 0; }
}

record SizeValue(int width, int height) implements Size {
    static final Size EMPTY = new SizeValue(0, 0);

    SizeValue {
        if (width < 0 || height < 0) throw new IllegalArgumentException("Width and height must not be negative");
    }

    @Override
    public String toString() {
        return width + "x" + height;
    }
}
