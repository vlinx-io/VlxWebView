package io.vlinx.webview.browser.event;

/**
 * Indicates that the browser has gained focus. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.browser.event.FocusGained}.
 *
 * <p>In off-screen rendering mode, focus is granted by the caller ({@code browser.focus()}, UI component focus gain,
 * or clicking the page), and this event is emitted when the engine accepts focus.
 */
public interface FocusGained extends BrowserEvent {
}
