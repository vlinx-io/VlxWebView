package io.vlinx.webview.browser.event;

/**
 * Indicates that the browser is requesting focus. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.browser.event.FocusRequested}.
 *
 * <p>Emitted right before the engine takes focus, typically followed immediately by {@link FocusGained}.
 */
public interface FocusRequested extends BrowserEvent {
}
