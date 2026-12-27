package io.vlinx.webview.browser.event;

import io.vlinx.webview.MediaStreamType;

/** Indicates that the page has stopped capturing audio or video. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.browser.event.MediaStreamCaptureStopped}. */
public interface MediaStreamCaptureStopped extends BrowserEvent {
    /** Returns the type of media stream whose capture stopped. */
    MediaStreamType mediaStreamType();
}
