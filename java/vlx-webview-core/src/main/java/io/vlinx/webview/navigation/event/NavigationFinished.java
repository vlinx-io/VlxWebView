package io.vlinx.webview.navigation.event;

import io.vlinx.webview.frame.Frame;
import io.vlinx.webview.net.NetError;

/** Fired when a navigation finishes (committed, aborted, or superseded by a new navigation). Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.navigation.event.NavigationFinished}. */
public interface NavigationFinished extends NavigationEvent {
    /** The frame in which the navigation occurred. */
    Frame frame();

    /** The navigated URL. */
    String url();

    /** Returns {@code true} if this was a same-document navigation. */
    boolean isSameDocument();

    /** Returns {@code true} if this navigation only jumped to a fragment within the same document. */
    boolean isFragmentNavigation();

    /** Returns {@code true} if the navigation occurred in the main frame. */
    boolean isInMainFrame();

    /** Returns {@code true} if the navigation encountered a server redirect along the way. */
    boolean isServerRedirect();

    /** Returns {@code true} if the navigation has committed. */
    boolean hasCommitted();

    /** Returns {@code true} if the navigation resulted in an error page. */
    boolean isErrorPage();

    /** The error that caused the navigation failure, or {@link NetError#OK} on success. */
    NetError error();
}
