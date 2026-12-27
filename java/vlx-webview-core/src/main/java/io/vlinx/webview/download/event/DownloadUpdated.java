package io.vlinx.webview.download.event;

import io.vlinx.webview.ui.Progress;

import java.util.Optional;

/**
 * Event emitted repeatedly as download progress updates. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.download.event.DownloadUpdated}. Each accessor reflects a
 * snapshot at the time the event occurred.
 */
public interface DownloadUpdated extends DownloadEvent {

    /** Estimated current download speed in bytes per second. */
    long currentSpeed();

    /** Total file size in bytes, or -1 if the server did not provide a content length. */
    long totalBytes();

    /** Number of bytes received so far. */
    long receivedBytes();

    /** Approximate completion fraction (0 to 1), or empty when the total size is unknown. */
    Optional<Progress> progress();
}
