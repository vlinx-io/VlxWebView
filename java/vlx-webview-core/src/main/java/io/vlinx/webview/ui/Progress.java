package io.vlinx.webview.ui;

/** Fractional progress reported by an operation. */
public interface Progress {
    default float value() {
        return ((ProgressValue) this).value();
    }
}

final class ProgressValue implements Progress {
    private final float value;

    ProgressValue(float value) {
        this.value = value;
    }

    @Override
    public float value() {
        return value;
    }
}
