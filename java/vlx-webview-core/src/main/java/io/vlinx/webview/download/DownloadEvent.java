package io.vlinx.webview.download;

/**
 * Lifecycle and progress events emitted for a {@link Download}. Corresponds to the interfaces in
 * JxBrowser's {@code com.teamdev.jxbrowser.download.event} package.
 */
public sealed interface DownloadEvent {

    /** Returns the download associated with this event. */
    Download download();

    /** Emitted when download progress updates; fired repeatedly for the same download. */
    record Updated(Download download) implements DownloadEvent {
    }

    /** Emitted when the download is paused. */
    record Paused(Download download) implements DownloadEvent {
    }

    /** Emitted when the download finishes and the file has been written to disk. */
    record Finished(Download download) implements DownloadEvent {
    }

    /** Emitted when the download is canceled. */
    record Canceled(Download download) implements DownloadEvent {
    }

    /** Emitted when the download fails and is interrupted. */
    record Interrupted(Download download, DownloadInterruptReason reason)
            implements DownloadEvent {
    }
}
