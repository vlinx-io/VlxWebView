package io.vlinx.webview.capture;

/**
 * Kind of desktop capture source. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.capture.CaptureSourceType}.
 *
 * <p>Tab/browser-instance capture ({@code BROWSER} in JxBrowser) is not included; see
 * {@link CaptureSources#browsers()} for details.
 */
public enum CaptureSourceType {

    /** An entire display screen. */
    SCREEN,

    /** An individual application window. */
    WINDOW;

    /** Maps a wire-protocol ordinal to a {@link CaptureSourceType}, defaulting to {@link #SCREEN}. */
    public static CaptureSourceType of(int ordinal) {
        return ordinal == 1 ? WINDOW : SCREEN;
    }
}
