package io.vlinx.webview.download;

/**
 * Callback invoked when a download is about to start to decide where to save it or whether to
 * cancel it. Corresponds to JxBrowser's {@code StartDownloadCallback}.
 *
 * <p>Invoked on the instance's event thread and <b>must return immediately</b>. To prompt the
 * user with a file dialog, either return {@link DownloadDecision#cancel()} first and re-trigger
 * the download after the user picks a destination, or save to a temporary path and move the
 * completed file afterward.
 */
@FunctionalInterface
public interface DownloadHandler {

    DownloadDecision onStart(Download download);
}
