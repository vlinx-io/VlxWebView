package io.vlinx.webview.print.settings;

import io.vlinx.webview.print.PrintSettings;

/** Print setting controlling page orientation. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.print.settings.Orientation}. */
public interface Orientation<T extends PrintSettings> {

    /** Sets the page orientation. */
    T orientation(io.vlinx.webview.print.Orientation orientation);

    /** Returns the page orientation. */
    io.vlinx.webview.print.Orientation orientation();
}
