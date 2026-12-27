package io.vlinx.webview.swt.callback;

import io.vlinx.webview.browser.callback.PromptCallback;
import io.vlinx.webview.swt.BrowserView;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Default SWT presenter for JavaScript {@code prompt()} dialogs: displays a text input initialized
 * with the page's default text; invokes {@code action.ok(typedText)} on OK or
 * {@code action.cancel()} when cancelled or closed. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.view.swt.callback.DefaultPromptCallback}.
 */
public final class DefaultPromptCallback extends DefaultCallback implements PromptCallback {

    public DefaultPromptCallback(BrowserView view) {
        super(view);
    }

    @Override
    public void on(Params params, Action action) {
        AtomicReference<String> typed = new AtomicReference<>(params.text());
        int chosen = Dialogs.choose(widget(), params.title(), params.message(), params.text(), typed,
                List.of(params.okActionText(), params.cancelActionText()));
        if (chosen == 0) action.ok(typed.get());
        else action.cancel();
    }
}
