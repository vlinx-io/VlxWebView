package io.vlinx.webview.print.settings;

import io.vlinx.webview.print.PrintSettings;

/** Print setting controlling page-fitting behavior. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.print.settings.Fit}. */
public interface Fit<T extends PrintSettings> {

    /** Sets the page-fitting mode. */
    T fit(io.vlinx.webview.print.Fit fit);

    /** Returns the page-fitting mode. */
    io.vlinx.webview.print.Fit fit();
}
