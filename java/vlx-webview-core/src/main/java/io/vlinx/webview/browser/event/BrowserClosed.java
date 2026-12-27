package io.vlinx.webview.browser.event;

/**
 * Indicates that the browser has been closed, either after an explicit {@code close()} call or
 * because the host process exited. Emitted at most once; no further typed events are delivered afterward.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.browser.event.BrowserClosed}.
 */
public interface BrowserClosed extends BrowserEvent {
}
