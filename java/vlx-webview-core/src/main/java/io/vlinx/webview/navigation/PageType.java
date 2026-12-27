package io.vlinx.webview.navigation;

/** Type of page in a navigation history entry. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.navigation.PageType}. */
public enum PageType {
    /** A normally loaded page. */
    NORMAL,
    /** Loading failed and the engine's error page is displayed. */
    PAGE_TYPE_ERROR
}
