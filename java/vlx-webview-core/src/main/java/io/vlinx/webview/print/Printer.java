package io.vlinx.webview.print;

/** A printer device (including the built-in "Save as PDF" printer). Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.print.Printer}. */
public interface Printer<PrintSettingsT extends PrintSettings> {

    /** Returns the system device identifier, such as the CUPS queue name. */
    String deviceName();

    /** Returns the human-readable display name of the printer. */
    String printerName();

    /** Returns the capabilities supported by this printer. */
    Capabilities capabilities();

    /** Returns the print job associated with this print request for configuring settings and subscribing to events. */
    PrintJob<PrintSettingsT> printJob();
}
