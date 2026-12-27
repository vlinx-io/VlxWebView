package io.vlinx.webview.print.settings;

import io.vlinx.webview.print.PrintSettings;

/** Print setting controlling whether headers and footers are printed. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.print.settings.PrintHeaderFooter}. */
public interface PrintHeaderFooter<T extends PrintSettings> {

    /** Enables printing headers and footers. */
    T enablePrintingHeaderFooter();

    /** Disables printing headers and footers. */
    T disablePrintingHeaderFooter();

    /** Returns whether printing headers and footers is enabled. */
    boolean isPrintingHeaderFooterEnabled();
}
