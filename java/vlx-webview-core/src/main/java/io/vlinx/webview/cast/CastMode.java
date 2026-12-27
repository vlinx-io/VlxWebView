package io.vlinx.webview.cast;

/**
 * Media casting mode. Because CEF's media router supports only presentation sessions (casting a
 * {@code cast:} or DIAL application URL to a receiver) and does not support tab or desktop
 * mirroring, active sessions always report {@link #PRESENTATION}.
 */
public enum CastMode {
    PRESENTATION, BROWSER, SCREEN, REMOTE_PLAYBACK
}
