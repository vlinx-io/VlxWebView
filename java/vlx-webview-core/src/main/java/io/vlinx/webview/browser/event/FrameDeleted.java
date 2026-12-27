package io.vlinx.webview.browser.event;

import io.vlinx.webview.frame.Frame;

/** Indicates that a frame has been deleted. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.browser.event.FrameDeleted}. */
public interface FrameDeleted extends BrowserEvent {
    /** Returns the deleted frame. */
    Frame frame();
}
