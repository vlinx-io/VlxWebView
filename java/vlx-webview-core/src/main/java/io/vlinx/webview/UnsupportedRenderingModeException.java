package io.vlinx.webview;

import java.util.Objects;

/**
 * Thrown when an operation is not supported in the browser's current {@link RenderingMode}.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.browser.UnsupportedRenderingModeException}.
 */
public final class UnsupportedRenderingModeException extends IllegalStateException {

    private final RenderingMode currentRenderingMode;

    /**
     * @throws NullPointerException if {@code currentRenderingMode} is {@code null}
     */
    public UnsupportedRenderingModeException(RenderingMode currentRenderingMode) {
        super("not supported in rendering mode " + Objects.requireNonNull(currentRenderingMode, "currentRenderingMode"));
        this.currentRenderingMode = currentRenderingMode;
    }

    /** Returns the active rendering mode that rejected the operation. */
    public RenderingMode currentRenderingMode() {
        return currentRenderingMode;
    }
}
