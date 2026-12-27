package io.vlinx.webview.print.settings;

import io.vlinx.webview.print.PrintSettings;

/** Print setting controlling the output PDF file path. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.print.settings.PdfFilePath}. */
public interface PdfFilePath<T extends PrintSettings> {

    /** Sets the output PDF file path. */
    T pdfFilePath(java.nio.file.Path pdfFilePath);

    /** Returns the output PDF file path, or empty if not set. */
    java.util.Optional<java.nio.file.Path> pdfFilePath();
}
