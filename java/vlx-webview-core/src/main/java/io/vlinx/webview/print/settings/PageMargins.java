package io.vlinx.webview.print.settings;

import io.vlinx.webview.print.PrintSettings;

/** Print setting controlling page margins. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.print.settings.PageMargins}. */
public interface PageMargins<T extends PrintSettings> {

    /** Sets the page margins. */
    T pageMargins(io.vlinx.webview.print.PageMargins pageMargins);

    /** Returns the page margins. */
    io.vlinx.webview.print.PageMargins pageMargins();
}
