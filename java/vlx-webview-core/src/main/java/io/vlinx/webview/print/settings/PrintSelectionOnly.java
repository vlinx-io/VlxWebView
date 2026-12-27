package io.vlinx.webview.print.settings;

import io.vlinx.webview.print.PrintSettings;

/** Print setting controlling whether only the current selection is printed. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.print.settings.PrintSelectionOnly}. */
public interface PrintSelectionOnly<T extends PrintSettings> {

    /** Enables printing only the selected content. */
    T enablePrintingSelectionOnly();

    /** Disables selection-only printing so the full page is printed. */
    T disablePrintingSelectionOnly();

    /** Returns whether selection-only printing is enabled. */
    boolean isPrintingSelectionOnlyEnabled();
}
