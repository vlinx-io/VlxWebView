package io.vlinx.webview.swt.callback;

import io.vlinx.webview.browser.callback.BeforeUnloadCallback;
import io.vlinx.webview.swt.BrowserView;
import java.util.List;

/**
 * Default SWT presenter for {@code beforeunload} confirmation dialogs: invokes {@code leave()}
 * when the leave/reload action is chosen, or {@code stay()} when cancelled or closed.
 * Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.view.swt.callback.DefaultBeforeUnloadCallback}.
 */
public final class DefaultBeforeUnloadCallback extends DefaultCallback implements BeforeUnloadCallback {

    public DefaultBeforeUnloadCallback(BrowserView view) {
        super(view);
    }

    @Override
    public void on(Params params, Action action) {
        int chosen = Dialogs.choose(widget(), params.title(), params.message(), null, null,
                List.of(params.leaveActionText(), params.stayActionText()));
        if (chosen == 0) action.leave();
        else action.stay();
    }
}
