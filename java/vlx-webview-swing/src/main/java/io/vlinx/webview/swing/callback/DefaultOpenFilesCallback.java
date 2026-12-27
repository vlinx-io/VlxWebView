package io.vlinx.webview.swing.callback;

import io.vlinx.webview.browser.callback.OpenFilesCallback;
import io.vlinx.webview.swing.BrowserView;
import java.nio.file.Path;
import java.util.List;

/**
 * Default presentation when a page requests selecting multiple files: shows a multi-select Swing file chooser;
 * selecting files replies with {@code open(files...)}, while canceling or closing the window replies with
 * {@code cancel()}.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.view.swing.callback.DefaultOpenFilesCallback}.
 */
public final class DefaultOpenFilesCallback extends DefaultCallback implements OpenFilesCallback {

    public DefaultOpenFilesCallback(BrowserView view) {
        super(view);
    }

    @Override
    public void on(Params params, Action action) {
        List<Path> chosen = Dialogs.chooseFiles(widget(), "Open", false, true, "", "",
                params.acceptableExtensions(), params.filterDescription(), true);
        if (chosen.isEmpty()) action.cancel();
        else action.open(chosen.toArray(Path[]::new));
    }
}
