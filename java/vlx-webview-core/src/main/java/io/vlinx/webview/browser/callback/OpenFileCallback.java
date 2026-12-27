package io.vlinx.webview.browser.callback;

import io.vlinx.webview.callback.AsyncCallbackAction;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

/**
 * Invoked when a page requests selecting a single file ({@code <input type=file>}). Register with
 * {@code browser.set(OpenFileCallback.class, ...)}; corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.browser.callback.OpenFileCallback}. Implementations may show a file
 * chooser dialog or supply a path programmatically. If the callback throws an exception, it defaults
 * to {@code cancel()}; the callback runs on a dedicated callback thread and may respond asynchronously
 * from any thread.
 */
public interface OpenFileCallback extends BrowserAsyncCallback<OpenFileCallback.Params, OpenFileCallback.Action> {

    /** Parameters of the file selection request. */
    interface Params {

        /** Suggested initial directory, or an empty string if not provided by Chromium. */
        String suggestedDirectory();

        /** Acceptable file extensions (without leading dots) derived from the input's {@code accept} attribute, or an empty list if unrestricted. */
        List<String> acceptableExtensions();

        /** Human-readable description of the extension filter (e.g. {@code "Image Files"}), or an empty string if unrestricted. */
        String filterDescription();

        /** Returns {@code true} if all files are accepted and an {@code "All files"} filter option should be shown. */
        boolean acceptAll();
    }

    /** Callback response action; may only be invoked once. */
    final class Action extends AsyncCallbackAction<List<Path>> {

        public Action(Consumer<List<Path>> consumer) {
            super(consumer);
        }

        /** Completes selection with the given file. */
        public void open(Path filePath) {
            respond(List.of(filePath.toAbsolutePath()));
        }

        /** Cancels file selection. */
        public void cancel() {
            respond(List.of());
        }
    }
}
