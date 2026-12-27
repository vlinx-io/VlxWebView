package io.vlinx.webview.browser.callback;

import io.vlinx.webview.callback.AsyncCallbackAction;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

/**
 * Invoked when a page requests choosing a destination file path for saving (e.g. via
 * {@code showSaveFilePicker}). Register with {@code browser.set(SaveFileCallback.class, ...)};
 * corresponds to JxBrowser's {@code com.teamdev.jxbrowser.browser.callback.SaveFileCallback}.
 * Implementations may show a save dialog or supply a path programmatically. If the callback throws an
 * exception, it defaults to {@code cancel()}; the callback runs on a dedicated callback thread and may
 * respond asynchronously from any thread.
 */
public interface SaveFileCallback extends BrowserAsyncCallback<SaveFileCallback.Params, SaveFileCallback.Action> {

    /** Parameters of the save-file selection request. */
    interface Params {

        /** Suggested file name. */
        String suggestedFileName();

        /** Suggested destination directory. */
        String suggestedDirectory();

        /** Acceptable file extensions (without leading dots), or an empty list if unrestricted. */
        List<String> acceptableExtensions();

        /** Human-readable description of the extension filter (e.g. {@code "Image Files"}), or an empty string if unrestricted. */
        String filterDescription();

        /** Returns {@code true} if all file types are accepted and an {@code "All files"} filter option should be shown. */
        boolean acceptAll();
    }

    /** Callback response action; may only be invoked once. */
    final class Action extends AsyncCallbackAction<List<Path>> {

        public Action(Consumer<List<Path>> consumer) {
            super(consumer);
        }

        /** Saves to the given file path. */
        public void save(Path filePath) {
            respond(List.of(filePath.toAbsolutePath()));
        }

        /** Cancels save-file selection. */
        public void cancel() {
            respond(List.of());
        }
    }
}
