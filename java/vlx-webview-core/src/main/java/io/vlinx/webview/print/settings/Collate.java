package io.vlinx.webview.print.settings;

import io.vlinx.webview.print.PrintSettings;

/** Print setting controlling collated printing. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.print.settings.Collate}. */
public interface Collate<T extends PrintSettings> {

    /** Enables collated printing. */
    T enableCollatePrinting();

    /** Disables collated printing. */
    T disableCollatePrinting();

    /** Returns {@code true} if collated printing is enabled. */
    boolean isCollatePrintingEnabled();
}
