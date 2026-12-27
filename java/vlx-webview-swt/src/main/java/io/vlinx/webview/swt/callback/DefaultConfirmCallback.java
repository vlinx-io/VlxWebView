package io.vlinx.webview.swt.callback;

import io.vlinx.webview.browser.callback.ConfirmCallback;
import io.vlinx.webview.swt.BrowserView;
import java.util.List;

/**
 * Default SWT presenter for JavaScript {@code confirm()} dialogs: invokes {@code action.ok()}
 * on OK or {@code action.cancel()} when cancelled or closed. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.view.swt.callback.DefaultConfirmCallback}.
 */
public final class DefaultConfirmCallback extends DefaultCallback implements ConfirmCallback {

    public DefaultConfirmCallback(BrowserView view) {
        super(view);
    }

    @Override
    public void on(Params params, Action action) {
        int chosen = Dialogs.choose(widget(), params.title(), params.message(), null, null,
                List.of(params.okActionText(), params.cancelActionText()));
        if (chosen == 0) action.ok();
        else action.cancel();
    }
}
