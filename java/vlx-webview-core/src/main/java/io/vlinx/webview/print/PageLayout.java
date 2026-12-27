package io.vlinx.webview.print;

/**
 * Immutable print layout settings, providing an ergonomic value-object alternative with {@code withXxx} copy methods
 * corresponding to JxBrowser's {@code print.settings.*} interfaces.
 *
 * <p>Start from {@link #defaults()} and customize individual options as needed:
 *
 * <pre>{@code
 * PageLayout settings = PageLayout.defaults()
 *         .withPaperSize(PaperSize.A4)
 *         .withOrientation(Orientation.LANDSCAPE)
 *         .withMargins(PageMargins.ofMillimeters(10))
 *         .withPageRanges("1-3,5");
 * }</pre>
 *
 * @param paperSize         target paper size
 * @param orientation       page orientation
 * @param margins           page margins
 * @param printBackgrounds  whether to print CSS background colors and images ({@code false} by default, matching Chromium)
 * @param scale             scale factor ({@code 1.0} is 100%)
 * @param preferCssPageSize whether CSS {@code @page size} declarations take precedence over {@code paperSize}
 * @param pageRanges        1-based page ranges to print (for example, {@code "1-5,8,11-13"}), or empty string for all pages
 * @param printHeaderFooter whether to render header and footer templates
 * @param headerTemplate    HTML template for the page header; see {@link #withHeaderTemplate}
 * @param footerTemplate    HTML template for the page footer
 * @param taggedPdf         whether to generate a tagged (accessible) PDF
 * @param documentOutline   whether to generate a PDF document outline (bookmarks)
 */
public record PageLayout(PaperSize paperSize,
                            Orientation orientation,
                            PageMargins margins,
                            boolean printBackgrounds,
                            double scale,
                            boolean preferCssPageSize,
                            String pageRanges,
                            boolean printHeaderFooter,
                            String headerTemplate,
                            String footerTemplate,
                            boolean taggedPdf,
                            boolean documentOutline) {

    private static final PageLayout DEFAULTS = new PageLayout(
            PaperSize.LETTER, Orientation.PORTRAIT, PageMargins.defaults(),
            false, 1.0, false, "", false, "", "", false, false);

    /** Returns default settings: Letter paper, portrait, default margins, no backgrounds, no header/footer, all pages. */
    public static PageLayout defaults() {
        return DEFAULTS;
    }

    public PageLayout withPaperSize(PaperSize paperSize) {
        return new PageLayout(paperSize, orientation, margins, printBackgrounds, scale,
                preferCssPageSize, pageRanges, printHeaderFooter, headerTemplate,
                footerTemplate, taggedPdf, documentOutline);
    }

    public PageLayout withOrientation(Orientation orientation) {
        return new PageLayout(paperSize, orientation, margins, printBackgrounds, scale,
                preferCssPageSize, pageRanges, printHeaderFooter, headerTemplate,
                footerTemplate, taggedPdf, documentOutline);
    }

    public PageLayout withMargins(PageMargins margins) {
        return new PageLayout(paperSize, orientation, margins, printBackgrounds, scale,
                preferCssPageSize, pageRanges, printHeaderFooter, headerTemplate,
                footerTemplate, taggedPdf, documentOutline);
    }

    public PageLayout withPrintBackgrounds(boolean printBackgrounds) {
        return new PageLayout(paperSize, orientation, margins, printBackgrounds, scale,
                preferCssPageSize, pageRanges, printHeaderFooter, headerTemplate,
                footerTemplate, taggedPdf, documentOutline);
    }

    public PageLayout withScale(double scale) {
        return new PageLayout(paperSize, orientation, margins, printBackgrounds, scale,
                preferCssPageSize, pageRanges, printHeaderFooter, headerTemplate,
                footerTemplate, taggedPdf, documentOutline);
    }

    /** Maps custom percentage scaling to a PDF scale factor; non-custom scaling uses the default scale ({@code 1.0}). */
    public PageLayout withScaling(Scaling scaling) {
        java.util.Objects.requireNonNull(scaling, "scaling");
        return withScale(scaling instanceof Scaling.CustomScaling custom
                ? custom.scaleFactor() / 100.0 : DEFAULTS.scale());
    }

    public PageLayout withPreferCssPageSize(boolean preferCssPageSize) {
        return new PageLayout(paperSize, orientation, margins, printBackgrounds, scale,
                preferCssPageSize, pageRanges, printHeaderFooter, headerTemplate,
                footerTemplate, taggedPdf, documentOutline);
    }

    /** Sets 1-based page ranges to print (for example, {@code "1-5,8,11-13"}); an empty string prints all pages. */
    public PageLayout withPageRanges(String pageRanges) {
        return new PageLayout(paperSize, orientation, margins, printBackgrounds, scale,
                preferCssPageSize, pageRanges, printHeaderFooter, headerTemplate,
                footerTemplate, taggedPdf, documentOutline);
    }

    public PageLayout withPageRange(PageRange pageRange) {
        java.util.Objects.requireNonNull(pageRange, "pageRange");
        return withPageRanges(pageRange.from() + "-" + pageRange.to());
    }

    public PageLayout withPrintHeaderFooter(boolean printHeaderFooter) {
        return new PageLayout(paperSize, orientation, margins, printBackgrounds, scale,
                preferCssPageSize, pageRanges, printHeaderFooter, headerTemplate,
                footerTemplate, taggedPdf, documentOutline);
    }

    /**
     * Sets the HTML template for the page header. {@link #withPrintHeaderFooter} must also be enabled for it to appear.
     *
     * <p>Elements carrying the following CSS classes are populated automatically:
     * {@code date} (print date), {@code title} (document title), {@code url} (page URL),
     * {@code pageNumber} (current page number), and {@code totalPages} (total pages).
     * For example, {@code "<span class=title></span>"} renders the document title.
     */
    public PageLayout withHeaderTemplate(String headerTemplate) {
        return new PageLayout(paperSize, orientation, margins, printBackgrounds, scale,
                preferCssPageSize, pageRanges, printHeaderFooter, headerTemplate,
                footerTemplate, taggedPdf, documentOutline);
    }

    /** Sets the HTML template for the page footer, using the same placeholders as {@link #withHeaderTemplate}. */
    public PageLayout withFooterTemplate(String footerTemplate) {
        return new PageLayout(paperSize, orientation, margins, printBackgrounds, scale,
                preferCssPageSize, pageRanges, printHeaderFooter, headerTemplate,
                footerTemplate, taggedPdf, documentOutline);
    }

    public PageLayout withTaggedPdf(boolean taggedPdf) {
        return new PageLayout(paperSize, orientation, margins, printBackgrounds, scale,
                preferCssPageSize, pageRanges, printHeaderFooter, headerTemplate,
                footerTemplate, taggedPdf, documentOutline);
    }

    public PageLayout withDocumentOutline(boolean documentOutline) {
        return new PageLayout(paperSize, orientation, margins, printBackgrounds, scale,
                preferCssPageSize, pageRanges, printHeaderFooter, headerTemplate,
                footerTemplate, taggedPdf, documentOutline);
    }
}
