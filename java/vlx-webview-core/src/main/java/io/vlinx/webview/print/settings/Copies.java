package io.vlinx.webview.print.settings;

import io.vlinx.webview.print.PrintSettings;

/** Print setting controlling the number of copies. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.print.settings.Copies}. */
public interface Copies<T extends PrintSettings> {

    /** Sets the number of copies. */
    T copies(int copies);

    /** Returns the number of copies. */
    int copies();
}
