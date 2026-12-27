package io.vlinx.webview.print;

/**
 * A single print job. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.print.PrintJob}.
 * Observers can subscribe to events such as {@link io.vlinx.webview.print.event.PrintCompleted}.
 */
public interface PrintJob<PrintSettingT extends PrintSettings>
        extends io.vlinx.webview.event.Observable<io.vlinx.webview.print.event.PrintJobEvent> {

    /** Returns the settings for this print job; call {@link PrintSettings#apply()} after making changes. */
    PrintSettingT settings();
}
