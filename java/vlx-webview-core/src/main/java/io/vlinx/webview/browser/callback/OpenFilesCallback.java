package io.vlinx.webview.browser.callback;

import io.vlinx.webview.callback.AsyncCallbackAction;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

/**
 * Invoked when a page requests selecting multiple files ({@code <input type=file multiple>}). Register
 * with {@code browser.set(OpenFilesCallback.class, ...)}; corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.browser.callback.OpenFilesCallback}. Implementations may show a file
 * chooser dialog or supply paths programmatically. If the callback throws an exception, it defaults
 * to {@code cancel()}; the callback runs on a dedicated callback thread and may respond asynchronously
 * from any thread.
 */
public interface OpenFilesCallback extends BrowserAsyncCallback<OpenFilesCallback.Params, OpenFilesCallback.Action> {

    /** Parameters of the multiple-file selection request. */
    interface Params {

        /** Acceptable file extensions (without leading dots) derived from the input's {@code accept} attribute, or an empty list if unrestricted. */
        List<String> acceptableExtensions();

        /** Human-readable description of the extension filter (e.g. {@code "Image Files"}), or an empty string if unrestricted. */
        String filterDescription();
    }

    /** Callback response action; may only be invoked once. */
    final class Action extends AsyncCallbackAction<List<Path>> {

        public Action(Consumer<List<Path>> consumer) {
            super(consumer);
        }

        /** Completes selection with the given files. */
        public void open(Path... filePaths) {
            respond(java.util.Arrays.stream(filePaths).map(Path::toAbsolutePath).toList());
        }

        /** Cancels file selection. */
        public void cancel() {
            respond(List.of());
        }
    }
}
