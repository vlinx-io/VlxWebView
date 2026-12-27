package io.vlinx.webview.browser.event;

/** Indicates that the page title has changed. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.browser.event.TitleChanged}. */
public interface TitleChanged extends BrowserEvent {
    /** Returns the new page title. */
    String title();
}
