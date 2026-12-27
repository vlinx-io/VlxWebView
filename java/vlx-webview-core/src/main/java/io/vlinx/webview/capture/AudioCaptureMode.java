package io.vlinx.webview.capture;

/**
 * Controls whether system audio is captured alongside video during screen capture.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.capture.AudioCaptureMode}.
 */
public enum AudioCaptureMode {

    /** Capture system loopback audio provided by the engine alongside video. */
    CAPTURE,

    /** Ignore audio and capture video only. */
    IGNORE
}
