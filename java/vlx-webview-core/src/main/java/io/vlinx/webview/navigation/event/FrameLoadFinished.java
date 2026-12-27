package io.vlinx.webview.navigation.event;

import io.vlinx.webview.frame.Frame;

/** Fired when a frame has finished loading. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.navigation.event.FrameLoadFinished}. */
public interface FrameLoadFinished extends NavigationEvent {
    /** The frame that finished loading. */
    Frame frame();

    /** The loaded URL. */
    String url();
}
