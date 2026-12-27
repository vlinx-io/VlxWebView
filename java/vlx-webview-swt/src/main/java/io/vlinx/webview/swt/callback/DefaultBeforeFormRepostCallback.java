package io.vlinx.webview.swt.callback;

import io.vlinx.webview.browser.callback.BeforeFormRepostCallback;
import io.vlinx.webview.swt.BrowserView;
import java.util.List;

/**
 * Default SWT presenter for form resubmission confirmation: shows a two-button dialog using the
 * engine-supplied title, message, and button labels; invokes {@code repost()} on accept or
 * {@code cancel()} when cancelled or closed. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.view.swt.callback.DefaultBeforeFormRepostCallback}.
 */
public final class DefaultBeforeFormRepostCallback extends DefaultCallback implements BeforeFormRepostCallback {

    public DefaultBeforeFormRepostCallback(BrowserView view) {
        super(view);
    }

    @Override
    public void on(Params params, Action action) {
        int chosen = Dialogs.choose(widget(), params.title(), params.message(), null, null,
                List.of(params.repostActionText(), params.cancelActionText()));
        if (chosen == 0) action.repost();
        else action.cancel();
    }
}
