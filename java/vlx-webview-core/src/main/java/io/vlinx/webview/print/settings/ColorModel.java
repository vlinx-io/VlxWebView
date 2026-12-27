package io.vlinx.webview.print.settings;

import io.vlinx.webview.print.PrintSettings;

/** Print setting controlling the color model. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.print.settings.ColorModel}. */
public interface ColorModel<T extends PrintSettings> {

    /** Sets the color model. */
    T colorModel(io.vlinx.webview.print.ColorModel colorModel);

    /** Returns the color model. */
    io.vlinx.webview.print.ColorModel colorModel();
}
