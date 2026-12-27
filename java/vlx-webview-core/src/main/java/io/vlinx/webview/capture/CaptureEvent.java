package io.vlinx.webview.capture;

/**
 * Lifecycle events for a screen capture session. Corresponds to JxBrowser's
 * {@code browser.event.CaptureSessionStarted} and {@code capture.event.CaptureSessionStopped}.
 */
public sealed interface CaptureEvent {

    CaptureSession session();

    /** Fired when a capture session has started and the page has received the media stream. */
    record Started(CaptureSession session) implements CaptureEvent {
    }

    /**
     * Fired when a capture session has ended or failed to start.
     *
     * @param reason empty string on normal termination (when the page stops the track or
     *               {@link CaptureSession#stop()} is called); otherwise the engine error message
     *               when capture fails to start, such as
     *               {@code NotReadableError: Could not start video source} (which on macOS almost
     *               always indicates missing Screen Recording permission; see
     *               {@link CaptureSources#screenRecordingPermitted()})
     */
    record Stopped(CaptureSession session, String reason) implements CaptureEvent {
    }
}
