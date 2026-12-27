package io.vlinx.webview.cast;

/** Current connection state of a media receiver. CEF reports whether an active route exists ({@link #AVAILABLE} or {@link #CONNECTED}, or {@link #UNAVAILABLE} once gone). */
public enum MediaReceiverState {
    AVAILABLE, CONNECTING, CONNECTED, DISCONNECTING, UNAVAILABLE
}
