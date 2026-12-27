package io.vlinx.webview.navigation.event;

/** Fired when a navigation starts. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.navigation.event.NavigationStarted}. */
public interface NavigationStarted extends NavigationEvent {
    /** The target URL of the navigation. */
    String url();

    /** Returns {@code true} if this is a same-document navigation (e.g., {@code pushState} or fragment change). */
    boolean isSameDocument();

    /** Returns {@code true} if the navigation occurs in the main frame. */
    boolean isInMainFrame();
}
