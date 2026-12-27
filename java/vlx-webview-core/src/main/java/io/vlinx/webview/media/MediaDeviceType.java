package io.vlinx.webview.media;

/**
 * Categories of media devices.
 *
 * <p>Provides finer granularity than JxBrowser's {@code MediaDeviceType} (which only distinguishes
 * {@code AUDIO_DEVICE} and {@code VIDEO_DEVICE}): devices are categorized into input and output
 * following the browser's own {@code navigator.mediaDevices.enumerateDevices()} classification
 * (see {@link MediaDevices}).
 */
public enum MediaDeviceType {

    /** Audio capture device such as a microphone. Corresponds to {@code audioinput}. */
    AUDIO_INPUT("audioinput"),
    /** Audio playback device such as speakers or headphones. Corresponds to {@code audiooutput}. */
    AUDIO_OUTPUT("audiooutput"),
    /** Video capture device such as a webcam. Corresponds to {@code videoinput}. */
    VIDEO_INPUT("videoinput"),
    /** Unrecognized device kind. */
    UNKNOWN("");

    private final String kind;

    MediaDeviceType(String kind) {
        this.kind = kind;
    }

    /** Returns the browser-level device kind string. */
    public String kind() {
        return kind;
    }

    public static MediaDeviceType fromKind(String kind) {
        for (MediaDeviceType type : values()) {
            if (type.kind.equals(kind)) {
                return type;
            }
        }
        return UNKNOWN;
    }
}
