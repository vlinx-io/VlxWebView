package io.vlinx.webview.download.event;

import io.vlinx.webview.download.Download;

/** Common base interface for download events, corresponding to JxBrowser's {@code com.teamdev.jxbrowser.download.event.DownloadEvent}. */
public interface DownloadEvent {

    /** Returns the download associated with this event. */
    Download download();
}
