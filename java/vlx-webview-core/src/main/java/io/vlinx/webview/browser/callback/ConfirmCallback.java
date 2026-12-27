package io.vlinx.webview.browser.callback;

import io.vlinx.webview.callback.AsyncCallbackAction;
import io.vlinx.webview.dialog.JsDialogResponse;

import java.util.function.Consumer;

/**
 * Invoked when a web page calls {@code window.confirm()}. Register with
 * {@code browser.set(ConfirmCallback.class, (params, tell) -> ...)}; corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.browser.callback.ConfirmCallback}. If the callback throws an exception,
 * it defaults to {@code cancel()}.
 */
public interface ConfirmCallback extends BrowserAsyncCallback<ConfirmCallback.Params, ConfirmCallback.Action> {

    /** Parameters of the confirm dialog request. */
    interface Params {

        /** Engine-localized dialog title. */
        String title();

        /** Message text passed to {@code confirm()}. */
        String message();

        /** Localized label for the "OK" button. */
        String okActionText();

        /** Localized label for the "Cancel" button. */
        String cancelActionText();

        /** URL of the page that triggered the dialog. */
        String url();
    }

    /** Callback response action; may only be invoked once. */
    final class Action extends AsyncCallbackAction<JsDialogResponse> {

        public Action(Consumer<JsDialogResponse> consumer) {
            super(consumer);
        }

        /** Confirms the dialog, returning {@code true} to the page. */
        public void ok() {
            respond(JsDialogResponse.ok());
        }

        /** Cancels the dialog, returning {@code false} to the page. */
        public void cancel() {
            respond(JsDialogResponse.cancel());
        }
    }
}
