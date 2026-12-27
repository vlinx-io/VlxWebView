package io.vlinx.webview.browser.event;

/**
 * Indicates that the browser has switched to a new render process and it is ready. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.browser.event.RenderProcessStarted}.
 *
 * <p>Emitted once on initial load, and emitted again whenever navigating to another site switches the process
 * or when reloading after a render process crash.
 */
public interface RenderProcessStarted extends BrowserEvent {
}
