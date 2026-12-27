package io.vlinx.webview.print.event;

/** Event fired when the page count to be printed has been determined. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.print.event.PageCountUpdated}. */
public interface PageCountUpdated extends PrintJobEvent {

    /** Returns the number of pages to print (after applying page range filters). */
    int pageCount();
}
