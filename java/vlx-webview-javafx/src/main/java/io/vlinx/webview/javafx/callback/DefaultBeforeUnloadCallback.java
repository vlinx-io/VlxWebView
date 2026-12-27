package io.vlinx.webview.javafx.callback;

import io.vlinx.webview.browser.callback.BeforeUnloadCallback;
import io.vlinx.webview.javafx.BrowserView;
import java.util.List;

/**
 * Default JavaFX presentation for page {@code beforeunload} dialogs: choosing leave (or reload)
 * calls {@code leave()}, while choosing stay/cancel or closing the dialog calls {@code stay()}.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.view.javafx.callback.DefaultBeforeUnloadCallback}.
 */
public final class DefaultBeforeUnloadCallback extends DefaultCallback implements BeforeUnloadCallback {

    public DefaultBeforeUnloadCallback(BrowserView view) {
        super(view);
    }

    @Override
    public void on(Params params, Action action) {
        int chosen = Dialogs.choose(widget(), params.title(), params.message(), null,
                List.of(params.leaveActionText(), params.stayActionText()));
        if (chosen == 0) action.leave();
        else action.stay();
    }
}
