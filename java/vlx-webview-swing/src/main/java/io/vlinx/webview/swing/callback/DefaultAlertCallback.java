package io.vlinx.webview.swing.callback;

import io.vlinx.webview.browser.callback.AlertCallback;
import io.vlinx.webview.swing.BrowserView;
import javax.swing.JOptionPane;

/**
 * Default presentation for page {@code alert()} dialogs: shows a single-button dialog and replies with
 * {@code ok()} once dismissed.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.view.swing.callback.DefaultAlertCallback}.
 */
public final class DefaultAlertCallback extends DefaultCallback implements AlertCallback {

    public DefaultAlertCallback(BrowserView view) {
        super(view);
    }

    @Override
    public void on(Params params, Action action) {
        Dialogs.choose(widget(), params.title(), params.message(), new String[]{params.okActionText()}, JOptionPane.INFORMATION_MESSAGE);
        action.ok();
    }
}
