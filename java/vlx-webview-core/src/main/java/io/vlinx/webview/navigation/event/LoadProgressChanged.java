package io.vlinx.webview.navigation.event;

/** Fired when the page loading progress changes. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.navigation.event.LoadProgressChanged}. */
public interface LoadProgressChanged extends NavigationEvent {
    /** Loading progress in the range {@code [0.0, 1.0]}. */
    double progress();
}
