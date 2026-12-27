package io.vlinx.webview.print.settings;

import io.vlinx.webview.print.PrintSettings;

/** Print setting controlling paper size. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.print.settings.PaperSize}. */
public interface PaperSize<T extends PrintSettings> {

    /** Sets the paper size. */
    T paperSize(io.vlinx.webview.print.PaperSize paperSize);

    /** Returns the paper size. */
    io.vlinx.webview.print.PaperSize paperSize();
}
