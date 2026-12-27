package io.vlinx.webview.capture;

import java.util.Objects;

/**
 * Decision returned in response to a screen capture request.
 * Corresponds to JxBrowser's {@code StartCaptureSessionCallback.Action}.
 *
 * <p>Three decisions are supported:
 *
 * <pre>{@code
 * CaptureDecision.selectSource(source, AudioCaptureMode.IGNORE) // Capture the specified source
 * CaptureDecision.cancel()                                      // Deny the capture request
 * CaptureDecision.engineDefault()                               // Let the engine choose the default source
 * }</pre>
 *
 * <p>Note that Chromium's built-in source picker dialog ({@code showSelectSourceDialog()} in JxBrowser)
 * is not available in CEF off-screen rendering mode because Chromium's browser UI layer is absent.
 * To let users choose interactively, present a custom UI populated from {@link CaptureRequest#sources()}.
 */
public final class CaptureDecision {

    /** Aligned with the action constants in native {@code capture_shim.h}. */
    static final int ACTION_SELECT = 0;
    static final int ACTION_CANCEL = 1;
    static final int ACTION_DEFAULT = 2;

    private final int action;
    private final String sourceId;
    private final boolean audio;

    private CaptureDecision(int action, String sourceId, boolean audio) {
        this.action = action;
        this.sourceId = sourceId;
        this.audio = audio;
    }

    /** Captures the specified source with the given audio capture mode. */
    public static CaptureDecision selectSource(CaptureSource source, AudioCaptureMode audio) {
        Objects.requireNonNull(source, "source");
        return new CaptureDecision(ACTION_SELECT, source.id(), audio == AudioCaptureMode.CAPTURE);
    }

    /** Captures the specified source without audio. */
    public static CaptureDecision selectSource(CaptureSource source) {
        return selectSource(source, AudioCaptureMode.IGNORE);
    }

    /** Denies the capture request. The page receives a {@code NotAllowedError}, matching user cancellation. */
    public static CaptureDecision cancel() {
        return new CaptureDecision(ACTION_CANCEL, "", false);
    }

    /**
     * Delegates source selection to the engine's default behavior. In CEF this captures the entire
     * primary screen (see {@code libcef/browser/media_access_query.cc}).
     *
     * <p>Behaves identically to having no {@link CaptureHandler} installed, except session start
     * and stop events are still delivered.
     */
    public static CaptureDecision engineDefault() {
        return new CaptureDecision(ACTION_DEFAULT, "", false);
    }

    int action() {
        return action;
    }

    String sourceId() {
        return sourceId;
    }

    boolean audio() {
        return audio;
    }
}
