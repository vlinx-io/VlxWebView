package io.vlinx.webview.print;

/** Page margins. Custom public factory methods take values in points (1 point = 1/72 inch). */
public interface PageMargins {
    enum Kind { DEFAULT, NONE, CUSTOM }

    static PageMargins defaultMargins() { return FixedMarginsValue.DEFAULT; }
    static PageMargins defaults() { return defaultMargins(); }
    static PageMargins none() { return FixedMarginsValue.NONE; }

    /** Creates custom margins in points ordered {@code (left, right, top, bottom)}; negative values throw {@link IllegalArgumentException}. */
    static CustomMargins of(int left, int right, int top, int bottom) {
        if (left < 0 || right < 0 || top < 0 || bottom < 0) {
            throw new IllegalArgumentException("Page margins must not be negative");
        }
        return new PointMarginsValue(left, right, top, bottom);
    }

    /** Creates uniform margins specified in millimeters, preserving micron rounding and PDF encoding precision. */
    static PageMargins ofMillimeters(double all) {
        if (!Double.isFinite(all) || all < 0 || all * 1000.0 > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Page margin in millimeters is out of valid range");
        }
        return new FixedMarginsValue(Kind.CUSTOM, (int) Math.round(all * 1000.0));
    }

    default Kind kind() {
        return this instanceof CustomMargins ? Kind.CUSTOM : ((FixedMarginsValue) this).kind();
    }

    interface CustomMargins extends PageMargins {
        default int left() { return ((PointMarginsValue) this).left(); }
        default int right() { return ((PointMarginsValue) this).right(); }
        default int top() { return ((PointMarginsValue) this).top(); }
        default int bottom() { return ((PointMarginsValue) this).bottom(); }
    }
}

record PointMarginsValue(int left, int right, int top, int bottom)
        implements PageMargins.CustomMargins {}

record FixedMarginsValue(PageMargins.Kind kind, int microns) implements PageMargins {
    static final PageMargins DEFAULT = new FixedMarginsValue(PageMargins.Kind.DEFAULT, 0);
    static final PageMargins NONE = new FixedMarginsValue(PageMargins.Kind.NONE, 0);
}
