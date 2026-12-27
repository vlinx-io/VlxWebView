package io.vlinx.webview.download;

import java.nio.file.Path;

/**
 * Decision on where to save a download or whether to cancel it. Corresponds to JxBrowser's
 * {@code StartDownloadCallback.Action} ({@code download(Path)} and {@code cancel()}).
 */
public final class DownloadDecision {

    private static final DownloadDecision CANCEL = new DownloadDecision(false, "");
    private static final DownloadDecision DEFAULT_PATH = new DownloadDecision(true, "");

    private final boolean proceed;
    private final String path;

    private DownloadDecision(boolean proceed, String path) {
        this.proceed = proceed;
        this.path = path;
    }

    /** Saves to the specified file path (must include the file name, not just a directory). Parent directories are created by the engine if absent. */
    public static DownloadDecision saveTo(Path path) {
        return new DownloadDecision(true, path.toAbsolutePath().toString());
    }

    /**
     * Proceeds with the download at the engine's default download directory using the suggested file name.
     */
    public static DownloadDecision saveWithSuggestedName() {
        return DEFAULT_PATH;
    }

    /** Cancels the download. */
    public static DownloadDecision cancel() {
        return CANCEL;
    }

    public boolean proceed() {
        return proceed;
    }

    public String path() {
        return path;
    }
}
