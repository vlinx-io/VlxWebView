package io.vlinx.webview.javafx.callback;

import io.vlinx.webview.browser.callback.BeforeFormRepostCallback;
import io.vlinx.webview.javafx.BrowserView;
import java.util.List;

/**
 * Default JavaFX presentation before resubmitting a form: displays the engine-provided title,
 * message, and action buttons; choosing repost calls {@code repost()}, while choosing cancel or
 * closing the dialog calls {@code cancel()}. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.view.javafx.callback.DefaultBeforeFormRepostCallback}.
 */
public final class DefaultBeforeFormRepostCallback extends DefaultCallback implements BeforeFormRepostCallback {

    public DefaultBeforeFormRepostCallback(BrowserView view) {
        super(view);
    }

    @Override
    public void on(Params params, Action action) {
        int chosen = Dialogs.choose(widget(), params.title(), params.message(), null,
                List.of(params.repostActionText(), params.cancelActionText()));
        if (chosen == 0) action.repost();
        else action.cancel();
    }
}
