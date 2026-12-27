package io.vlinx.webview.swt.callback;

import io.vlinx.webview.browser.callback.AlertCallback;
import io.vlinx.webview.swt.BrowserView;
import java.util.List;

/**
 * Default SWT presenter for JavaScript {@code alert()} dialogs: shows a single-button dialog and
 * invokes {@code action.ok()} when dismissed. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.view.swt.callback.DefaultAlertCallback}.
 */
public final class DefaultAlertCallback extends DefaultCallback implements AlertCallback {

    public DefaultAlertCallback(BrowserView view) {
        super(view);
    }

    @Override
    public void on(Params params, Action action) {
        Dialogs.choose(widget(), params.title(), params.message(), null, null, List.of(params.okActionText()));
        action.ok();
    }
}
