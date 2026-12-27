package io.vlinx.webview.browser.event;

/**
 * Indicates that the browser has lost focus. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.browser.event.FocusLost}.
 *
 * <p>Emitted when focus is removed while the browser holds focus ({@code browser.unfocus()} or UI component focus loss);
 * not emitted if the browser was already unfocused.
 */
public interface FocusLost extends BrowserEvent {
}
