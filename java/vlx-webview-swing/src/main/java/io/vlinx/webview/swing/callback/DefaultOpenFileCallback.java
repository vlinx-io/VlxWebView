package io.vlinx.webview.swing.callback;

import io.vlinx.webview.browser.callback.OpenFileCallback;
import io.vlinx.webview.swing.BrowserView;
import java.nio.file.Path;
import java.util.List;

/**
 * Default presentation when a page requests selecting a single file: shows a Swing file chooser filtered by the
 * page's acceptable extensions; selecting a file replies with {@code open(file)}, while canceling or closing the
 * window replies with {@code cancel()}.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.view.swing.callback.DefaultOpenFileCallback}.
 */
public final class DefaultOpenFileCallback extends DefaultCallback implements OpenFileCallback {

    public DefaultOpenFileCallback(BrowserView view) {
        super(view);
    }

    @Override
    public void on(Params params, Action action) {
        List<Path> chosen = Dialogs.chooseFiles(widget(), "Open", false, false, params.suggestedDirectory(), "",
                params.acceptableExtensions(), params.filterDescription(), params.acceptAll());
        if (chosen.isEmpty()) action.cancel();
        else action.open(chosen.get(0));
    }
}
