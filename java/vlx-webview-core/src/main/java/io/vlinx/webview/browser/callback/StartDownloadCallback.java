package io.vlinx.webview.browser.callback;

import io.vlinx.webview.callback.AsyncCallbackAction;
import io.vlinx.webview.download.Download;
import io.vlinx.webview.download.DownloadDecision;
import io.vlinx.webview.frame.Frame;

import java.nio.file.Path;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Invoked when a file download is about to start. Register with
 * {@code browser.set(StartDownloadCallback.class, ...)}; corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.browser.callback.StartDownloadCallback}.
 *
 * <p>The callback runs on a dedicated callback thread and may respond asynchronously from any thread.
 * If the callback throws an exception, it defaults to {@code cancel()}. When neither this callback nor
 * another download handler is registered, downloads do not start.
 */
public interface StartDownloadCallback extends BrowserAsyncCallback<StartDownloadCallback.Params, StartDownloadCallback.Action> {

    /** Parameters of the download request. */
    interface Params {

        /** Download instance about to start. Event listeners may be attached immediately via {@code on(...)} without missing initial updates. */
        Download download();

        /**
         * Frame that initiated the download, if known. Because the engine does not report the originating
         * frame directly, this returns the main frame when the download URL shares its origin, or empty
         * otherwise.
         */
        Optional<Frame> frame();
    }

    /** Callback response action; may only be invoked once. */
    final class Action extends AsyncCallbackAction<DownloadDecision> {

        public Action(Consumer<DownloadDecision> consumer) {
            super(consumer);
        }

        /** Proceeds with downloading to the specified file path; relative paths are resolved against the current working directory. */
        public void download(Path destFilePath) {
            respond(DownloadDecision.saveTo(destFilePath.toAbsolutePath()));
        }

        /** Cancels the download. */
        public void cancel() {
            respond(DownloadDecision.cancel());
        }
    }
}
