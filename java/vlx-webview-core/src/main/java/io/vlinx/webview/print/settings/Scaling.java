package io.vlinx.webview.print.settings;

import io.vlinx.webview.print.PrintSettings;

/** Print setting controlling page scaling. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.print.settings.Scaling}. */
public interface Scaling<T extends PrintSettings> {

    /** Sets the scaling factor. */
    T scaling(io.vlinx.webview.print.Scaling scaling);

    /** Returns the scaling factor. */
    io.vlinx.webview.print.Scaling scaling();
}
