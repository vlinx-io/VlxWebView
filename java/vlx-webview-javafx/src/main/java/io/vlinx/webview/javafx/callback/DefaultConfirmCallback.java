package io.vlinx.webview.javafx.callback;

import io.vlinx.webview.browser.callback.ConfirmCallback;
import io.vlinx.webview.javafx.BrowserView;
import java.util.List;

/**
 * Default JavaFX presentation for page {@code confirm()} dialogs: choosing OK calls {@code ok()},
 * while choosing Cancel or closing the dialog calls {@code cancel()}. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.view.javafx.callback.DefaultConfirmCallback}.
 */
public final class DefaultConfirmCallback extends DefaultCallback implements ConfirmCallback {

    public DefaultConfirmCallback(BrowserView view) {
        super(view);
    }

    @Override
    public void on(Params params, Action action) {
        int chosen = Dialogs.choose(widget(), params.title(), params.message(), null,
                List.of(params.okActionText(), params.cancelActionText()));
        if (chosen == 0) action.ok();
        else action.cancel();
    }
}
