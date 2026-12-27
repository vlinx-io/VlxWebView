package io.vlinx.webview.browser.event;

import io.vlinx.webview.MediaStreamType;

/** Indicates that the page has started capturing audio or video. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.browser.event.MediaStreamCaptureStarted}. */
public interface MediaStreamCaptureStarted extends BrowserEvent {
    /** Returns the type of media stream being captured. */
    MediaStreamType mediaStreamType();
}
