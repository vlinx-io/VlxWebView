package io.vlinx.webview.browser.event;

import io.vlinx.webview.Browser;

/**
 * JxBrowser-style typed browser event, corresponding to {@code com.teamdev.jxbrowser.browser.event.BrowserEvent}.
 * Subscribe via {@code browser.on(TitleChanged.class, e -> ...)}; events are dispatched on the instance's event thread.
 * Observers subscribed to the top-level {@code io.vlinx.webview.BrowserEvent} catch-all do not receive this group
 * to avoid duplicate notifications for the same event.
 */
public interface BrowserEvent extends io.vlinx.webview.BrowserEvent {

    /** Returns the browser instance that emitted this event. */
    Browser browser();
}
