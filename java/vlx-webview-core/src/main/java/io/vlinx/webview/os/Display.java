package io.vlinx.webview.os;

/**
 * Represents the display on which the browser resides, obtained via {@code browser.display()}.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.os.Display}.
 */
public interface Display {

    /**
     * Returns the display scale factor (for example, {@code 2.0f} on Retina displays).
     * The browser renders frames at this scale factor and exposes it as {@code devicePixelRatio} in web pages.
     */
    float scaleFactor();
}
