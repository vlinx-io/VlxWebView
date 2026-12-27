package io.vlinx.webview.print;

/** A 1-based inclusive page number range. Bounds are validated against the document page count at print time. */
public interface PageRange {
    static PageRange of(int from, int to) {
        if (from < 1 || from > to) {
            throw new IllegalArgumentException("Page range requires from >= 1 and from <= to");
        }
        return new PageRangeValue(from, to);
    }

    default int from() { return ((PageRangeValue) this).from(); }
    default int to() { return ((PageRangeValue) this).to(); }
}

record PageRangeValue(int from, int to) implements PageRange {}
