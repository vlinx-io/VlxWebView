package io.vlinx.webview.print;

/** The "Save as PDF" printer. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.print.PdfPrinter}. */
public interface PdfPrinter<PrintSettingT extends PrintSettings> extends Printer<PrintSettingT> {

    /** Common settings shared by all PDF print jobs. */
    interface Settings<T extends Settings<T>> extends PrintSettings,
            io.vlinx.webview.print.settings.PageRanges<T>, io.vlinx.webview.print.settings.PagesPerSheet<T>,
            io.vlinx.webview.print.settings.PdfFilePath<T>, io.vlinx.webview.print.settings.Scaling<T> {
    }

    /** Settings for saving a web page as a PDF. */
    interface HtmlSettings extends Settings<HtmlSettings>,
            io.vlinx.webview.print.settings.FooterTemplate<HtmlSettings>, io.vlinx.webview.print.settings.HeaderTemplate<HtmlSettings>,
            io.vlinx.webview.print.settings.Orientation<HtmlSettings>, io.vlinx.webview.print.settings.PageMargins<HtmlSettings>,
            io.vlinx.webview.print.settings.PaperSize<HtmlSettings>, io.vlinx.webview.print.settings.PrintBackgrounds<HtmlSettings>,
            io.vlinx.webview.print.settings.PrintHeaderFooter<HtmlSettings>, io.vlinx.webview.print.settings.PrintSelectionOnly<HtmlSettings> {
    }

    /** Settings for saving a PDF document as a PDF. */
    interface PdfSettings extends Settings<PdfSettings> {
    }
}
