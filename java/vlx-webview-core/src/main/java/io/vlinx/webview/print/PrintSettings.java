package io.vlinx.webview.print;

/**
 * Settings for a print job. Concrete setting capabilities are composed from interfaces under
 * {@code print.settings}; chain your changes and call {@link #apply()} to commit them.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.print.PrintSettings}.
 */
public interface PrintSettings {

    /** Commits the modified settings to this print job; if not called, default settings are used. */
    void apply();
}
