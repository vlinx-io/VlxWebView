package io.vlinx.webview.print.settings;

import io.vlinx.webview.print.PrintSettings;

/** Print setting controlling the page header HTML template. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.print.settings.HeaderTemplate}. */
public interface HeaderTemplate<T extends PrintSettings> {

    /** Sets the header HTML template (supports CSS classes {@code pageNumber}, {@code totalPages}, {@code title}, {@code url}, and {@code date}). */
    T header(String header);

    /** Returns the header HTML template. */
    String header();
}
