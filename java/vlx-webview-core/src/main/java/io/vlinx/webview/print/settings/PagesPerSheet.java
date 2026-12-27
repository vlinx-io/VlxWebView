package io.vlinx.webview.print.settings;

import io.vlinx.webview.print.PrintSettings;

/** Print setting controlling the number of pages printed per sheet. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.print.settings.PagesPerSheet}. */
public interface PagesPerSheet<T extends PrintSettings> {

    /** Sets the number of pages per sheet. */
    T pagesPerSheet(io.vlinx.webview.print.PagesPerSheet pagesPerSheet);

    /** Returns the number of pages per sheet. */
    io.vlinx.webview.print.PagesPerSheet pagesPerSheet();
}
