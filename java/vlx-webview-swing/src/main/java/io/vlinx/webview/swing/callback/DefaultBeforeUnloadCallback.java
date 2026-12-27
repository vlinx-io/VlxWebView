package io.vlinx.webview.swing.callback;

import io.vlinx.webview.browser.callback.BeforeUnloadCallback;
import io.vlinx.webview.swing.BrowserView;
import javax.swing.JOptionPane;

/**
 * Default presentation for page {@code beforeunload} dialogs: choosing leave (or reload) replies with
 * {@code leave()}, while choosing cancel or closing the window replies with {@code stay()}.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.view.swing.callback.DefaultBeforeUnloadCallback}.
 */
public final class DefaultBeforeUnloadCallback extends DefaultCallback implements BeforeUnloadCallback {

    public DefaultBeforeUnloadCallback(BrowserView view) {
        super(view);
    }

    @Override
    public void on(Params params, Action action) {
        int chosen = Dialogs.choose(widget(), params.title(), params.message(),
                new String[]{params.leaveActionText(), params.stayActionText()}, JOptionPane.WARNING_MESSAGE);
        if (chosen == 0) action.leave();
        else action.stay();
    }
}
