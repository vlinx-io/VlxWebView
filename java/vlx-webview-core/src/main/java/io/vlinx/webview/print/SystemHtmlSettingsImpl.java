package io.vlinx.webview.print;

/** Implementation of {@link SystemPrinter.HtmlSettings}. */
final class SystemHtmlSettingsImpl implements SystemPrinter.HtmlSettings {
    final SettingsState state = new SettingsState();

    @Override public SystemPrinter.HtmlSettings pageRanges(java.util.Set<PageRange> pageRanges) { state.pageRanges(pageRanges); return this; }
    @Override public SystemPrinter.HtmlSettings pageRanges(PageRange... pageRanges) { state.pageRanges(java.util.Set.of(java.util.Objects.requireNonNull(pageRanges, "pageRanges"))); return this; }
    @Override public java.util.Set<PageRange> pageRanges() { return state.pageRanges; }
    @Override public SystemPrinter.HtmlSettings pagesPerSheet(PagesPerSheet pagesPerSheet) { SettingsState.onePerSheet(pagesPerSheet); state.pagesPerSheet = pagesPerSheet; return this; }
    @Override public PagesPerSheet pagesPerSheet() { return state.pagesPerSheet; }
    @Override public SystemPrinter.HtmlSettings scaling(Scaling scaling) { state.scaling = java.util.Objects.requireNonNull(scaling, "scaling"); return this; }
    @Override public Scaling scaling() { return state.scaling; }
    @Override public SystemPrinter.HtmlSettings footer(String footer) { state.footer = java.util.Objects.requireNonNull(footer, "footer"); return this; }
    @Override public String footer() { return state.footer; }
    @Override public SystemPrinter.HtmlSettings header(String header) { state.header = java.util.Objects.requireNonNull(header, "header"); return this; }
    @Override public String header() { return state.header; }
    @Override public SystemPrinter.HtmlSettings orientation(Orientation orientation) { state.orientation = java.util.Objects.requireNonNull(orientation, "orientation"); return this; }
    @Override public Orientation orientation() { return state.orientation; }
    @Override public SystemPrinter.HtmlSettings pageMargins(PageMargins pageMargins) { state.pageMargins = java.util.Objects.requireNonNull(pageMargins, "pageMargins"); return this; }
    @Override public PageMargins pageMargins() { return state.pageMargins; }
    @Override public SystemPrinter.HtmlSettings enablePrintingBackgrounds() { state.printBackgrounds = true; return this; }
    @Override public SystemPrinter.HtmlSettings disablePrintingBackgrounds() { state.printBackgrounds = false; return this; }
    @Override public boolean isPrintingBackgroundsEnabled() { return state.printBackgrounds; }
    @Override public SystemPrinter.HtmlSettings enablePrintingHeaderFooter() { state.printHeaderFooter = true; return this; }
    @Override public SystemPrinter.HtmlSettings disablePrintingHeaderFooter() { state.printHeaderFooter = false; return this; }
    @Override public boolean isPrintingHeaderFooterEnabled() { return state.printHeaderFooter; }
    @Override public SystemPrinter.HtmlSettings enablePrintingSelectionOnly() { throw SettingsState.noSelectionOnly(); }
    @Override public SystemPrinter.HtmlSettings disablePrintingSelectionOnly() { state.printSelectionOnly = false; return this; }
    @Override public boolean isPrintingSelectionOnlyEnabled() { return state.printSelectionOnly; }
    @Override public void apply() { state.applied = true; }
    @Override public SystemPrinter.HtmlSettings paperSize(PaperSize paperSize) { state.paperSize = java.util.Objects.requireNonNull(paperSize, "paperSize"); return this; }
    @Override public PaperSize paperSize() { return state.paperSize; }
    @Override public SystemPrinter.HtmlSettings enableCollatePrinting() { state.collate = true; return this; }
    @Override public SystemPrinter.HtmlSettings disableCollatePrinting() { state.collate = false; return this; }
    @Override public boolean isCollatePrintingEnabled() { return state.collate; }
    @Override public SystemPrinter.HtmlSettings colorModel(ColorModel colorModel) { state.colorModel = java.util.Objects.requireNonNull(colorModel, "colorModel"); return this; }
    @Override public ColorModel colorModel() { return state.colorModel; }
    @Override public SystemPrinter.HtmlSettings copies(int copies) {
        if (copies < 1) throw new IllegalArgumentException("copies must be at least 1: " + copies);
        state.copies = copies;
        return this;
    }
    @Override public int copies() { return state.copies; }
    @Override public SystemPrinter.HtmlSettings duplexMode(DuplexMode duplexMode) { state.duplexMode = java.util.Objects.requireNonNull(duplexMode, "duplexMode"); return this; }
    @Override public DuplexMode duplexMode() { return state.duplexMode; }
}
