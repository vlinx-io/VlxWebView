package io.vlinx.webview.navigation.event;

/** Fired when a navigation is redirected by the server. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.navigation.event.NavigationRedirected}. */
public interface NavigationRedirected extends NavigationEvent {
    /** The redirect target URL. */
    String destinationUrl();
}
