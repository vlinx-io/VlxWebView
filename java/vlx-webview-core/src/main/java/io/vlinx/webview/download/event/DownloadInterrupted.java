package io.vlinx.webview.download.event;



/** Event indicating that a download failed and was interrupted. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.download.event.DownloadInterrupted}. */
public interface DownloadInterrupted extends DownloadEvent {

    /** Returns the reason for the interruption. */
    DownloadInterruptReason reason();
}
