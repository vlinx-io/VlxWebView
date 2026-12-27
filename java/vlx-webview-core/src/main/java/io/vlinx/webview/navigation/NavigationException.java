package io.vlinx.webview.navigation;

import io.vlinx.webview.net.NetError;

/** Thrown when a navigation fails; corresponds to JxBrowser's {@code com.teamdev.jxbrowser.navigation.NavigationException}. */
public final class NavigationException extends RuntimeException {

    private final NetError netError;

    public NavigationException(String message, NetError netError) {
        super(message);
        this.netError = netError;
    }

    /** Returns the network error code indicating why navigation failed. */
    public NetError netError() {
        return netError;
    }
}
