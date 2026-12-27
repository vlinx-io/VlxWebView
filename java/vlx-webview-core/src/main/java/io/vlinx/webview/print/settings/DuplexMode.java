package io.vlinx.webview.print.settings;

import io.vlinx.webview.print.PrintSettings;

/** Print setting controlling duplex (two-sided) printing. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.print.settings.DuplexMode}. */
public interface DuplexMode<T extends PrintSettings> {

    /** Sets the duplex mode. */
    T duplexMode(io.vlinx.webview.print.DuplexMode duplexMode);

    /** Returns the duplex mode. */
    io.vlinx.webview.print.DuplexMode duplexMode();
}
