package io.vlinx.webview.print;

/** Default implementation of {@link PdfPrinter.HtmlSettings}. */
final class PdfHtmlSettingsImpl implements PdfPrinter.HtmlSettings {
    final SettingsState state = new SettingsState();

    @Override public PdfPrinter.HtmlSettings pageRanges(java.util.Set<PageRange> pageRanges) { state.pageRanges(pageRanges); return this; }
    @Override public PdfPrinter.HtmlSettings pageRanges(PageRange... pageRanges) { state.pageRanges(java.util.Set.of(java.util.Objects.requireNonNull(pageRanges, "pageRanges"))); return this; }
    @Override public java.util.Set<PageRange> pageRanges() { return state.pageRanges; }
    @Override public PdfPrinter.HtmlSettings pagesPerSheet(PagesPerSheet pagesPerSheet) { SettingsState.onePerSheet(pagesPerSheet); state.pagesPerSheet = pagesPerSheet; return this; }
    @Override public PagesPerSheet pagesPerSheet() { return state.pagesPerSheet; }
    @Override public PdfPrinter.HtmlSettings scaling(Scaling scaling) { state.scaling = java.util.Objects.requireNonNull(scaling, "scaling"); return this; }
    @Override public Scaling scaling() { return state.scaling; }
    @Override public PdfPrinter.HtmlSettings footer(String footer) { state.footer = java.util.Objects.requireNonNull(footer, "footer"); return this; }
    @Override public String footer() { return state.footer; }
    @Override public PdfPrinter.HtmlSettings header(String header) { state.header = java.util.Objects.requireNonNull(header, "header"); return this; }
    @Override public String header() { return state.header; }
    @Override public PdfPrinter.HtmlSettings orientation(Orientation orientation) { state.orientation = java.util.Objects.requireNonNull(orientation, "orientation"); return this; }
    @Override public Orientation orientation() { return state.orientation; }
    @Override public PdfPrinter.HtmlSettings pageMargins(PageMargins pageMargins) { state.pageMargins = java.util.Objects.requireNonNull(pageMargins, "pageMargins"); return this; }
    @Override public PageMargins pageMargins() { return state.pageMargins; }
    @Override public PdfPrinter.HtmlSettings enablePrintingBackgrounds() { state.printBackgrounds = true; return this; }
    @Override public PdfPrinter.HtmlSettings disablePrintingBackgrounds() { state.printBackgrounds = false; return this; }
    @Override public boolean isPrintingBackgroundsEnabled() { return state.printBackgrounds; }
    @Override public PdfPrinter.HtmlSettings enablePrintingHeaderFooter() { state.printHeaderFooter = true; return this; }
    @Override public PdfPrinter.HtmlSettings disablePrintingHeaderFooter() { state.printHeaderFooter = false; return this; }
    @Override public boolean isPrintingHeaderFooterEnabled() { return state.printHeaderFooter; }
    @Override public PdfPrinter.HtmlSettings enablePrintingSelectionOnly() { throw SettingsState.noSelectionOnly(); }
    @Override public PdfPrinter.HtmlSettings disablePrintingSelectionOnly() { state.printSelectionOnly = false; return this; }
    @Override public boolean isPrintingSelectionOnlyEnabled() { return state.printSelectionOnly; }
    @Override public void apply() { state.applied = true; }
    @Override public PdfPrinter.HtmlSettings pdfFilePath(java.nio.file.Path pdfFilePath) { state.pdfFilePath = java.util.Objects.requireNonNull(pdfFilePath, "pdfFilePath"); return this; }
    @Override public java.util.Optional<java.nio.file.Path> pdfFilePath() { return state.pdfFilePathValue(); }
    @Override public PdfPrinter.HtmlSettings paperSize(PaperSize paperSize) { state.paperSize = java.util.Objects.requireNonNull(paperSize, "paperSize"); return this; }
    @Override public PaperSize paperSize() { return state.paperSize; }
}
