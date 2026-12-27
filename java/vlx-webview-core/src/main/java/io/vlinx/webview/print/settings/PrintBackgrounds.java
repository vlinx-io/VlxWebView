package io.vlinx.webview.print.settings;

import io.vlinx.webview.print.PrintSettings;

/** Print setting controlling whether background graphics are printed. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.print.settings.PrintBackgrounds}. */
public interface PrintBackgrounds<T extends PrintSettings> {

    /** Enables printing background colors and background images. */
    T enablePrintingBackgrounds();

    /** Disables printing backgrounds. */
    T disablePrintingBackgrounds();

    /** Returns whether printing backgrounds is enabled. */
    boolean isPrintingBackgroundsEnabled();
}
