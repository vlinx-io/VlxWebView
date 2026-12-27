package io.vlinx.webview.swing.callback;

import io.vlinx.webview.browser.callback.SaveFileCallback;
import io.vlinx.webview.swing.BrowserView;
import java.nio.file.Path;
import java.util.List;

/**
 * Default presentation when a page requests saving a file: shows a Swing save dialog pre-filled with the suggested
 * file name; confirming replies with {@code save(file)}, while canceling or closing the window replies with
 * {@code cancel()}.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.view.swing.callback.DefaultSaveFileCallback}.
 */
public final class DefaultSaveFileCallback extends DefaultCallback implements SaveFileCallback {

    public DefaultSaveFileCallback(BrowserView view) {
        super(view);
    }

    @Override
    public void on(Params params, Action action) {
        List<Path> chosen = Dialogs.chooseFiles(widget(), "Save", true, false, params.suggestedDirectory(),
                params.suggestedFileName(), params.acceptableExtensions(), params.filterDescription(), params.acceptAll());
        if (chosen.isEmpty()) action.cancel();
        else action.save(chosen.get(0));
    }
}
