package io.vlinx.webview.navigation.event;

import io.vlinx.webview.frame.Frame;

/** Fired when a frame's document has finished parsing ({@code DOMContentLoaded}). Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.navigation.event.FrameDocumentLoadFinished}. */
public interface FrameDocumentLoadFinished extends NavigationEvent {
    /** The frame whose document finished parsing. */
    Frame frame();
}
