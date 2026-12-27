package io.vlinx.webview;

/**
 * An entry in the browser's back/forward navigation history. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.navigation.NavigationEntry}.
 *
 * @param index       zero-based index in the history list, where {@code 0} is the oldest entry
 * @param current     whether this is the currently active history entry
 * @param url         final URL of this entry (after any redirects)
 * @param originalUrl initial URL requested by the user or application
 * @param title       page title
 * @param httpStatus  HTTP status code, or {@code 0} for non-HTTP pages (such as local pages)
 * @param timestamp   completion time of the most recent load, or {@link io.vlinx.webview.time.Timestamp#NONE} if not yet finished
 * @param errorPage   whether this entry displays an engine error page from a failed load
 * @param hasPostData whether this entry resulted from an HTTP POST submission (reloading resubmits the form)
 */
public record NavigationEntry(int index, boolean current, String url, String originalUrl,
                              String title, int httpStatus, io.vlinx.webview.time.Timestamp timestamp,
                              boolean errorPage, boolean hasPostData) {

    public NavigationEntry(int index, boolean current, String url, String originalUrl,
                           String title, int httpStatus, io.vlinx.webview.time.Timestamp timestamp) {
        this(index, current, url, originalUrl, title, httpStatus, timestamp, false, false);
    }

    /** Returns whether this entry represents a normal page or an error page, matching JxBrowser's {@code NavigationEntry.pageType()}. */
    public io.vlinx.webview.navigation.PageType pageType() {
        return errorPage ? io.vlinx.webview.navigation.PageType.PAGE_TYPE_ERROR
                : io.vlinx.webview.navigation.PageType.NORMAL;
    }
}
