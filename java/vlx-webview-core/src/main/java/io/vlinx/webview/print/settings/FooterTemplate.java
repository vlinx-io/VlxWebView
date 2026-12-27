package io.vlinx.webview.print.settings;

import io.vlinx.webview.print.PrintSettings;

/** Print setting controlling the page footer HTML template. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.print.settings.FooterTemplate}. */
public interface FooterTemplate<T extends PrintSettings> {

    /** Sets the footer HTML template (supports CSS classes {@code pageNumber}, {@code totalPages}, {@code title}, {@code url}, and {@code date}). */
    T footer(String footer);

    /** Returns the footer HTML template. */
    String footer();
}
