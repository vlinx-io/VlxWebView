package io.vlinx.webview.print;

/** A system printer device. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.print.SystemPrinter}. */
public interface SystemPrinter<PrintSettingT extends PrintSettings> extends Printer<PrintSettingT> {

    /** Common settings shared by all physical printer jobs. */
    interface Settings<T extends Settings<T>> extends PrintSettings,
            io.vlinx.webview.print.settings.Collate<T>, io.vlinx.webview.print.settings.ColorModel<T>,
            io.vlinx.webview.print.settings.Copies<T>, io.vlinx.webview.print.settings.DuplexMode<T>,
            io.vlinx.webview.print.settings.PageRanges<T>, io.vlinx.webview.print.settings.PagesPerSheet<T>,
            io.vlinx.webview.print.settings.PaperSize<T>, io.vlinx.webview.print.settings.Scaling<T> {
    }

    /** Settings for printing a web page. */
    interface HtmlSettings extends Settings<HtmlSettings>,
            io.vlinx.webview.print.settings.FooterTemplate<HtmlSettings>, io.vlinx.webview.print.settings.HeaderTemplate<HtmlSettings>,
            io.vlinx.webview.print.settings.Orientation<HtmlSettings>, io.vlinx.webview.print.settings.PageMargins<HtmlSettings>,
            io.vlinx.webview.print.settings.PrintBackgrounds<HtmlSettings>, io.vlinx.webview.print.settings.PrintHeaderFooter<HtmlSettings>,
            io.vlinx.webview.print.settings.PrintSelectionOnly<HtmlSettings> {
    }

    /** Settings for printing a PDF document. */
    interface PdfSettings extends Settings<PdfSettings>, io.vlinx.webview.print.settings.Fit<PdfSettings> {
    }
}
