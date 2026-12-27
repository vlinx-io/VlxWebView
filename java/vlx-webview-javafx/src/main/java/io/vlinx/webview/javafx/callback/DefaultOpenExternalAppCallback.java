package io.vlinx.webview.javafx.callback;

import io.vlinx.webview.browser.callback.OpenExternalAppCallback;
import io.vlinx.webview.javafx.BrowserView;
import java.util.List;

/**
 * Default JavaFX presentation when a page requests opening a link in an external application:
 * choosing open calls {@code open()}, while choosing cancel or closing the dialog calls {@code cancel()}.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.view.javafx.callback.DefaultOpenExternalAppCallback}.
 */
public final class DefaultOpenExternalAppCallback extends DefaultCallback implements OpenExternalAppCallback {

    public DefaultOpenExternalAppCallback(BrowserView view) {
        super(view);
    }

    @Override
    public void on(Params params, Action action) {
        int chosen = Dialogs.choose(widget(), params.title(), params.message(), null,
                List.of(params.openActionText(), params.cancelActionText()));
        if (chosen == 0) action.open();
        else action.cancel();
    }
}
