package io.vlinx.webview.print;

import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Shared mutable state backing print settings implementations. Defaults: all pages, one page per sheet, default scaling and margins, portrait, Letter paper, backgrounds and header/footer disabled, 1 copy, color, simplex, collated. */
class SettingsState {
    Set<PageRange> pageRanges = Set.of();
    PagesPerSheet pagesPerSheet = PagesPerSheet.ONE;
    Path pdfFilePath;
    Scaling scaling = Scaling.defaultScaling();
    String footer = "";
    String header = "";
    Orientation orientation = Orientation.PORTRAIT;
    PageMargins pageMargins = PageMargins.defaultMargins();
    PaperSize paperSize = PaperSize.LETTER;
    boolean printBackgrounds;
    boolean printHeaderFooter;
    boolean printSelectionOnly;
    boolean collate = true;
    ColorModel colorModel = ColorModel.COLOR;
    int copies = 1;
    DuplexMode duplexMode = DuplexMode.SIMPLEX;
    Fit fit = Fit.FIT_TO_PAGE;
    /** Whether {@code apply()} has been called. */
    volatile boolean applied;

    void pageRanges(Set<PageRange> ranges) {
        Objects.requireNonNull(ranges, "pageRanges");
        for (PageRange range : ranges) Objects.requireNonNull(range, "pageRange");
        pageRanges = Set.copyOf(new LinkedHashSet<>(ranges));
    }

    Optional<Path> pdfFilePathValue() {
        return Optional.ofNullable(pdfFilePath);
    }

    /** The engine's PDF printer only supports one page per sheet. */
    static void onePerSheet(PagesPerSheet value) {
        java.util.Objects.requireNonNull(value, "pagesPerSheet");
        if (value != PagesPerSheet.ONE) throw new UnsupportedOperationException("only one page per sheet is supported");
    }

    /** The engine's PDF printer does not support printing only the current selection. */
    static UnsupportedOperationException noSelectionOnly() {
        return new UnsupportedOperationException("printing the selection only is not supported");
    }

    /** Converts this state into a {@link PageLayout} for the browser engine. */
    PageLayout layout() {
        StringBuilder ranges = new StringBuilder();
        pageRanges.stream().sorted(java.util.Comparator.comparingInt(PageRange::from)).forEach(range -> {
            if (ranges.length() > 0) ranges.append(',');
            ranges.append(range.from()).append('-').append(range.to());
        });
        return PageLayout.defaults().withPaperSize(paperSize).withOrientation(orientation).withMargins(pageMargins)
                .withPrintBackgrounds(printBackgrounds).withScaling(scaling).withPageRanges(ranges.toString())
                .withPrintHeaderFooter(printHeaderFooter).withHeaderTemplate(header).withFooterTemplate(footer);
    }

    /** Converts this state into {@link PrintJobOptions} for the system print queue. */
    PrintJobOptions jobOptions() {
        PrintJobOptions.Duplex duplex = switch (duplexMode) {
            case LONG_EDGE -> PrintJobOptions.Duplex.LONG_EDGE;
            case SHORT_EDGE -> PrintJobOptions.Duplex.SHORT_EDGE;
            default -> PrintJobOptions.Duplex.SIMPLEX;
        };
        return PrintJobOptions.defaults().withCopies(copies).withDuplex(duplex)
                .withGrayscale(colorModel == ColorModel.GRAY).withCollate(collate);
    }
}
