package io.vlinx.webview.browser.event;

import io.vlinx.webview.frame.Frame;

/** Indicates that a frame has been created. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.browser.event.FrameCreated}. */
public interface FrameCreated extends BrowserEvent {
    /** Returns the newly created frame. */
    Frame frame();
}
