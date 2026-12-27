package io.vlinx.webview.capture;

/**
 * Parameters describing an incoming screen capture request from a web page.
 * Corresponds to JxBrowser's {@code StartCaptureSessionCallback.Params}.
 *
 * @param url                   URL of the page requesting capture
 * @param audioCaptureRequested whether the page requested audio in its capture constraints;
 *                              whether audio is actually granted is decided in {@link CaptureDecision}
 * @param sources               currently available capture sources along with OS permission status;
 *                              see {@link CaptureSources#screenRecordingPermitted()}
 * @param frame                 frame that initiated the capture request, or {@code null} if unknown
 */
public record CaptureRequest(String url, boolean audioCaptureRequested, CaptureSources sources,
                             io.vlinx.webview.frame.Frame frame) {

    public CaptureRequest(String url, boolean audioCaptureRequested, CaptureSources sources) {
        this(url, audioCaptureRequested, sources, null);
    }

    /** Returns the frame that initiated the screen capture request, if available. */
    public java.util.Optional<io.vlinx.webview.frame.Frame> frameOf() {
        return java.util.Optional.ofNullable(frame);
    }
}
