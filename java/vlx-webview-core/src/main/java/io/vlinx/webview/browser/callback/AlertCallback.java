package io.vlinx.webview.browser.callback;

import io.vlinx.webview.callback.AsyncCallbackAction;
import io.vlinx.webview.dialog.JsDialogResponse;

import java.util.function.Consumer;

/**
 * Invoked when a web page calls {@code window.alert()}. Register with
 * {@code browser.set(AlertCallback.class, (params, tell) -> ...)}; corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.browser.callback.AlertCallback}. If the callback throws an exception,
 * it defaults to {@code ok()}.
 */
public interface AlertCallback extends BrowserAsyncCallback<AlertCallback.Params, AlertCallback.Action> {

    /** Parameters of the alert dialog request. */
    interface Params {

        /** Engine-localized dialog title, e.g. {@code "example.com says"}. */
        String title();

        /** Message text passed to {@code alert()}. */
        String message();

        /** Localized label for the "OK" button. */
        String okActionText();

        /** URL of the page that triggered the dialog. */
        String url();
    }

    /** Callback response action; may only be invoked once. */
    final class Action extends AsyncCallbackAction<JsDialogResponse> {

        public Action(Consumer<JsDialogResponse> consumer) {
            super(consumer);
        }

        /** Notifies the engine that the alert dialog has been dismissed. */
        public void ok() {
            respond(JsDialogResponse.ok());
        }
    }
}
