package io.vlinx.webview.swing.callback;

import io.vlinx.webview.browser.callback.OpenExternalAppCallback;
import io.vlinx.webview.swing.BrowserView;
import javax.swing.JOptionPane;

/**
 * Default presentation when a page requests opening a link in an external application: choosing Open replies with
 * {@code open()}, while choosing Cancel or closing the window replies with {@code cancel()}.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.view.swing.callback.DefaultOpenExternalAppCallback}.
 */
public final class DefaultOpenExternalAppCallback extends DefaultCallback implements OpenExternalAppCallback {

    public DefaultOpenExternalAppCallback(BrowserView view) {
        super(view);
    }

    @Override
    public void on(Params params, Action action) {
        int chosen = Dialogs.choose(widget(), params.title(), params.message(),
                new String[]{params.openActionText(), params.cancelActionText()}, JOptionPane.QUESTION_MESSAGE);
        if (chosen == 0) action.open();
        else action.cancel();
    }
}
