package io.vlinx.webview.download;

/**
 * Current lifecycle state of a download. Corresponds one-to-one with the four values of
 * JxBrowser's {@code com.teamdev.jxbrowser.download.DownloadState}.
 */
public enum DownloadState {

    /** In progress: actively transferring or paused (check {@link Download#isPaused()}). */
    IN_PROGRESS,
    /** Completed; the file has been written to disk. */
    COMPLETE,
    /** Canceled. */
    CANCELLED,
    /** Interrupted due to an error; see {@link Download#interruptReason()} for the cause. */
    INTERRUPTED;

    public static DownloadState fromCode(int code) {
        return switch (code) {
            case 1 -> COMPLETE;
            case 2 -> CANCELLED;
            case 3 -> INTERRUPTED;
            default -> IN_PROGRESS;
        };
    }
}
