package io.vlinx.webview.swing.callback;

import io.vlinx.webview.browser.callback.ConfirmCallback;
import io.vlinx.webview.swing.BrowserView;
import javax.swing.JOptionPane;

/**
 * Default presentation for page {@code confirm()} dialogs: choosing OK replies with {@code ok()}, while choosing
 * Cancel or closing the window replies with {@code cancel()}.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.view.swing.callback.DefaultConfirmCallback}.
 */
public final class DefaultConfirmCallback extends DefaultCallback implements ConfirmCallback {

    public DefaultConfirmCallback(BrowserView view) {
        super(view);
    }

    @Override
    public void on(Params params, Action action) {
        int chosen = Dialogs.choose(widget(), params.title(), params.message(),
                new String[]{params.okActionText(), params.cancelActionText()}, JOptionPane.QUESTION_MESSAGE);
        if (chosen == 0) action.ok();
        else action.cancel();
    }
}
