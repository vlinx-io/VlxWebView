package io.vlinx.webview.swing.callback;

import io.vlinx.webview.browser.callback.StartDownloadCallback;
import io.vlinx.webview.swing.BrowserView;
import java.nio.file.Path;
import java.util.List;

/**
 * Default presentation before starting a download: shows a Swing save dialog starting in the user's {@code Downloads}
 * directory and pre-filled with the suggested file name; confirming replies with {@code download(file)}, while
 * canceling or closing the window replies with {@code cancel()}.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.view.swing.callback.DefaultStartDownloadCallback}.
 */
public final class DefaultStartDownloadCallback extends DefaultCallback implements StartDownloadCallback {

    public DefaultStartDownloadCallback(BrowserView view) {
        super(view);
    }

    @Override
    public void on(Params params, Action action) {
        String downloads = Path.of(System.getProperty("user.home"), "Downloads").toString();
        List<Path> chosen = Dialogs.chooseFiles(widget(), "Save", true, false, downloads,
                params.download().target().suggestedFileName(), List.of(), "", true);
        if (chosen.isEmpty()) action.cancel();
        else action.download(chosen.get(0));
    }
}
