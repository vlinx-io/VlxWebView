package io.vlinx.webview.print;

/**
 * Physical printer output options. Separated from {@link PageLayout} because the two groups
 * are handled by different subsystems: {@link PageLayout} controls Chromium's page layout,
 * whereas these options are passed to the system print queue.
 *
 * <p>Corresponds to JxBrowser's {@code print.settings.Copies}, {@code DuplexMode},
 * {@code ColorModel}, and {@code Collate} settings.
 *
 * @param copies    number of copies
 * @param duplex    duplex printing mode
 * @param grayscale whether to print in grayscale
 * @param collate   whether to collate multiple copies into complete sets rather than grouping identical pages
 */
public record PrintJobOptions(int copies, Duplex duplex, boolean grayscale, boolean collate) {

    public enum Duplex {
        /** Single-sided printing. */
        SIMPLEX,
        /** Double-sided printing flipped along the long edge (standard booklet/portrait binding). */
        LONG_EDGE,
        /** Double-sided printing flipped along the short edge (calendar/notepad binding). */
        SHORT_EDGE
    }

    private static final PrintJobOptions DEFAULTS =
            new PrintJobOptions(1, Duplex.SIMPLEX, false, true);

    public static PrintJobOptions defaults() {
        return DEFAULTS;
    }

    public PrintJobOptions withCopies(int copies) {
        return new PrintJobOptions(copies, duplex, grayscale, collate);
    }

    public PrintJobOptions withDuplex(Duplex duplex) {
        return new PrintJobOptions(copies, duplex, grayscale, collate);
    }

    public PrintJobOptions withGrayscale(boolean grayscale) {
        return new PrintJobOptions(copies, duplex, grayscale, collate);
    }

    public PrintJobOptions withCollate(boolean collate) {
        return new PrintJobOptions(copies, duplex, grayscale, collate);
    }
}
