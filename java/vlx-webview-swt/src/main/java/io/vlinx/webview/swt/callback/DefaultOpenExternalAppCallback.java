package io.vlinx.webview.swt.callback;

import io.vlinx.webview.browser.callback.OpenExternalAppCallback;
import io.vlinx.webview.swt.BrowserView;
import java.util.List;

/**
 * Default SWT presenter when a page requests opening a link in an external application: invokes
 * {@code action.open()} on Open or {@code action.cancel()} when cancelled or closed. Corresponds
 * to JxBrowser's {@code com.teamdev.jxbrowser.view.swt.callback.DefaultOpenExternalAppCallback}.
 */
public final class DefaultOpenExternalAppCallback extends DefaultCallback implements OpenExternalAppCallback {

    public DefaultOpenExternalAppCallback(BrowserView view) {
        super(view);
    }

    @Override
    public void on(Params params, Action action) {
        int chosen = Dialogs.choose(widget(), params.title(), params.message(), null, null,
                List.of(params.openActionText(), params.cancelActionText()));
        if (chosen == 0) action.open();
        else action.cancel();
    }
}
