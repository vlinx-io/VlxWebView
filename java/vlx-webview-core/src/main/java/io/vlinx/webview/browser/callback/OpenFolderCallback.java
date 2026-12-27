package io.vlinx.webview.browser.callback;

import io.vlinx.webview.callback.AsyncCallbackAction;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

/**
 * Invoked when a page requests selecting a directory ({@code <input type=file webkitdirectory>}).
 * Register with {@code browser.set(OpenFolderCallback.class, ...)}; corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.browser.callback.OpenFolderCallback}. Implementations may show a folder
 * chooser dialog or supply a path programmatically. If the callback throws an exception, it defaults
 * to {@code cancel()}; the callback runs on a dedicated callback thread and may respond asynchronously
 * from any thread.
 */
public interface OpenFolderCallback extends BrowserAsyncCallback<OpenFolderCallback.Params, OpenFolderCallback.Action> {

    /** Parameters of the directory selection request. */
    interface Params {

        /** Suggested initial directory, or an empty string if not provided by Chromium. */
        String suggestedDirectory();
    }

    /** Callback response action; may only be invoked once. */
    final class Action extends AsyncCallbackAction<List<Path>> {

        public Action(Consumer<List<Path>> consumer) {
            super(consumer);
        }

        /** Completes selection with the given directory. */
        public void open(Path folderPath) {
            respond(List.of(folderPath.toAbsolutePath()));
        }

        /** Cancels directory selection. */
        public void cancel() {
            respond(List.of());
        }
    }
}
