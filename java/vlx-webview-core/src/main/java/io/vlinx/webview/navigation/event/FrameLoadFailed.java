package io.vlinx.webview.navigation.event;

import io.vlinx.webview.frame.Frame;
import io.vlinx.webview.net.NetError;

/** Fired when a frame fails to load. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.navigation.event.FrameLoadFailed}. */
public interface FrameLoadFailed extends NavigationEvent {
    /** The frame that failed to load. */
    Frame frame();

    /** The URL that failed to load. */
    String url();

    /** The network error that caused the failure. */
    NetError error();
}
