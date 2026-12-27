package io.vlinx.webview.print;

/** Print content scaling; custom values are percentages where 100 represents original size. */
public interface Scaling {
    static Scaling defaultScaling() { return DefaultScalingValue.INSTANCE; }

    static CustomScaling custom(int scaleFactor) {
        if (scaleFactor < 10 || scaleFactor > 200) {
            throw new IllegalArgumentException("Scale percentage must be between 10 and 200");
        }
        return new CustomScalingValue(scaleFactor);
    }

    interface CustomScaling extends Scaling {
        default int scaleFactor() { return ((CustomScalingValue) this).scaleFactor(); }
    }
}

record CustomScalingValue(int scaleFactor) implements Scaling.CustomScaling {}
enum DefaultScalingValue implements Scaling { INSTANCE }
