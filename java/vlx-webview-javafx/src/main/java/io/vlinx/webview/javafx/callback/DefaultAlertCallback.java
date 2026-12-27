package io.vlinx.webview.javafx.callback;

import io.vlinx.webview.browser.callback.AlertCallback;
import io.vlinx.webview.javafx.BrowserView;
import java.util.List;

/**
 * Default JavaFX presentation for page {@code alert()} dialogs: shows a single-button OK dialog and
 * replies with {@code ok()} once dismissed. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.view.javafx.callback.DefaultAlertCallback}.
 */
public final class DefaultAlertCallback extends DefaultCallback implements AlertCallback {

    public DefaultAlertCallback(BrowserView view) {
        super(view);
    }

    @Override
    public void on(Params params, Action action) {
        Dialogs.choose(widget(), params.title(), params.message(), null, List.of(params.okActionText()));
        action.ok();
    }
}
