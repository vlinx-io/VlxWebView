package io.vlinx.webview.cast;

import java.util.Objects;

/**
 * Media source to cast. CEF accepts Cast application URLs ({@code cast:<appId>}, such as the
 * default media receiver {@code cast:CC1AD845}) and DIAL application URLs; plain HTTPS web URLs
 * (which correspond to tab mirroring in Cast) and desktop mirroring are not supported by CEF, so
 * JxBrowser's {@code browser()} and {@code screen()} factories are omitted.
 */
public record MediaSource(String url) {

    public MediaSource {
        Objects.requireNonNull(url);
    }

    /** Creates a presentation source from a {@code cast:<appId>} or DIAL application URL. */
    public static MediaSource presentation(String url) {
        return new MediaSource(url);
    }

    /** Creates a Cast application source for the specified Cast application ID. */
    public static MediaSource castApp(String appId) {
        return new MediaSource("cast:" + appId);
    }

    /** Returns Google's Default Media Receiver Cast application ({@code cast:CC1AD845}). */
    public static MediaSource defaultMediaReceiver() {
        return castApp("CC1AD845");
    }
}
