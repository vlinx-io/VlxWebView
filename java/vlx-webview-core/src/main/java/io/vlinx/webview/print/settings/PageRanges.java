package io.vlinx.webview.print.settings;

import io.vlinx.webview.print.PrintSettings;

/** Print setting controlling which page ranges are printed. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.print.settings.PageRanges}. */
public interface PageRanges<T extends PrintSettings> {

    /** Restricts printing to the specified page ranges; an empty set prints all pages. */
    T pageRanges(java.util.Set<io.vlinx.webview.print.PageRange> pageRanges);

    /** Restricts printing to the specified page ranges. */
    T pageRanges(io.vlinx.webview.print.PageRange... pageRanges);

    /** Returns the configured page ranges; an empty set indicates all pages. */
    java.util.Set<io.vlinx.webview.print.PageRange> pageRanges();
}
