package io.vlinx.webview.print;

import java.util.List;
import java.util.Optional;

/** Printers selectable for a print request. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.print.Printers}. */
public interface Printers<PdfT extends PrintSettings, SystemT extends PrintSettings> {

    /** Returns the built-in "Save as PDF" printer. */
    PdfPrinter<PdfT> pdfPrinter();

    /** Returns the system default printer, or empty if none is configured. */
    Optional<SystemPrinter<SystemT>> defaultPrinter();

    /** Returns an unmodifiable list of system printers. */
    List<SystemPrinter<SystemT>> list();
}
