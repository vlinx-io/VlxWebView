package io.vlinx.webview.browser.event;

/** Indicates that the status bar text has changed (for example, the URL of a hovered link). Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.browser.event.StatusChanged}. */
public interface StatusChanged extends BrowserEvent {
    /** Returns the new status bar text, or an empty string when cleared. */
    String statusText();
}
