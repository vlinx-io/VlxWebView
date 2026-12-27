package io.vlinx.webview.swing.callback;

import io.vlinx.webview.browser.callback.OpenFolderCallback;
import io.vlinx.webview.swing.BrowserView;
import java.nio.file.Path;

/**
 * Default presentation when a page requests selecting a folder ({@code <input type=file webkitdirectory>}): shows a
 * directories-only Swing chooser; selecting a folder replies with {@code open(folder)}, while canceling or closing
 * the window replies with {@code cancel()}.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.view.swing.callback.DefaultOpenFolderCallback}.
 */
public final class DefaultOpenFolderCallback extends DefaultCallback implements OpenFolderCallback {

    public DefaultOpenFolderCallback(BrowserView view) {
        super(view);
    }

    @Override
    public void on(Params params, Action action) {
        Path chosen = Dialogs.chooseFolder(widget(), "Select Folder", params.suggestedDirectory());
        if (chosen == null) action.cancel();
        else action.open(chosen);
    }
}
