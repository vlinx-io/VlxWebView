package io.vlinx.webview.zoom;

import java.util.List;

/**
 * A page zoom level expressed as a <b>scale factor</b>: {@code 1.0} is 100%, {@code 1.5} is 150%.
 *
 * <p>Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.zoom.ZoomLevel}, with matching
 * constant names and scale values.
 *
 * <p><b>Why a linear scale factor instead of Chromium's internal zoom level:</b> Chromium represents
 * zoom levels logarithmically with base 1.2 (each +1 step scales by 1.2x, so 150% corresponds to
 * roughly {@code 2.2239}). That logarithmic representation is opaque to callers, so this API exposes
 * linear multipliers and leaves the conversion to the native host.
 */
public final class ZoomLevel {

    public static final ZoomLevel P_25 = new ZoomLevel(0.25);
    public static final ZoomLevel P_33 = new ZoomLevel(1.0 / 3.0);
    public static final ZoomLevel P_50 = new ZoomLevel(0.5);
    public static final ZoomLevel P_67 = new ZoomLevel(2.0 / 3.0);
    public static final ZoomLevel P_75 = new ZoomLevel(0.75);
    public static final ZoomLevel P_80 = new ZoomLevel(0.8);
    public static final ZoomLevel P_90 = new ZoomLevel(0.9);
    public static final ZoomLevel P_100 = new ZoomLevel(1.0);
    public static final ZoomLevel P_110 = new ZoomLevel(1.1);
    public static final ZoomLevel P_125 = new ZoomLevel(1.25);
    public static final ZoomLevel P_150 = new ZoomLevel(1.5);
    public static final ZoomLevel P_175 = new ZoomLevel(1.75);
    public static final ZoomLevel P_200 = new ZoomLevel(2.0);
    public static final ZoomLevel P_250 = new ZoomLevel(2.5);
    public static final ZoomLevel P_300 = new ZoomLevel(3.0);
    public static final ZoomLevel P_400 = new ZoomLevel(4.0);
    public static final ZoomLevel P_500 = new ZoomLevel(5.0);

    private static final List<ZoomLevel> VALUES = List.of(
            P_25, P_33, P_50, P_67, P_75, P_80, P_90, P_100,
            P_110, P_125, P_150, P_175, P_200, P_250, P_300, P_400, P_500);

    private final double value;

    private ZoomLevel(double value) {
        this.value = value;
    }

    /**
     * Creates a zoom level for an arbitrary scale factor, not restricted to the browser menu presets.
     *
     * @param value validated via {@code Double.compare(value, +0.0)}; whether the page accepts the
     *              factor is determined by the zoom service
     */
    public static ZoomLevel of(double value) {
        if (Double.compare(value, +0.0) < 0) {
            throw new IllegalArgumentException("Zoom factor must not be negative: " + value);
        }
        for (ZoomLevel level : VALUES) {
            if (level.value == value || Math.abs(level.value - value) < 0.001) return level;
        }
        return new ZoomLevel(value);
    }

    /** Returns the standard browser menu zoom presets from 25% to 500%. */
    public static List<ZoomLevel> values() {
        return VALUES;
    }

    /** Returns the linear scale factor, where {@code 1.0} represents 100%. */
    public double value() {
        return value;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof ZoomLevel level && Double.compare(level.value, value) == 0;
    }

    @Override
    public int hashCode() {
        return Double.hashCode(value);
    }

    @Override
    public String toString() {
        return Math.round(value * 100) + "%";
    }
}
