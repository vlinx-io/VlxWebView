package io.vlinx.webview.swing.callback;

import io.vlinx.webview.browser.callback.BeforeFormRepostCallback;
import io.vlinx.webview.swing.BrowserView;
import javax.swing.JOptionPane;

/**
 * Default presentation before reposting a form: shows a dialog with the engine's title, message, and two buttons;
 * choosing repost replies with {@code repost()}, while choosing cancel or closing the window replies with
 * {@code cancel()}. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.view.swing.callback.DefaultBeforeFormRepostCallback}.
 */
public final class DefaultBeforeFormRepostCallback extends DefaultCallback implements BeforeFormRepostCallback {

    public DefaultBeforeFormRepostCallback(BrowserView view) {
        super(view);
    }

    @Override
    public void on(Params params, Action action) {
        int chosen = Dialogs.choose(widget(), params.title(), params.message(), new String[]{params.repostActionText(), params.cancelActionText()}, JOptionPane.PLAIN_MESSAGE);
        if (chosen == 0) action.repost();
        else action.cancel();
    }
}
