package io.vlinx.webview.ui;

/** A font size specified in pixels. */
public record FontSizeInPixels(int value) implements FontSize {

    public FontSizeInPixels {
        if (value < 0) throw new IllegalArgumentException("Font size must not be negative");
    }

    public static FontSizeInPixels of(int value) {
        return new FontSizeInPixels(value);
    }
}
