package io.vlinx.webview.browser.callback;

import io.vlinx.webview.callback.AsyncCallbackAction;
import io.vlinx.webview.dialog.JsDialogResponse;

import java.util.function.Consumer;

/**
 * Invoked when a web page calls {@code window.prompt()}. Register with
 * {@code browser.set(PromptCallback.class, (params, tell) -> ...)}; corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.browser.callback.PromptCallback}. If the callback throws an exception,
 * it defaults to {@code cancel()}.
 */
public interface PromptCallback extends BrowserAsyncCallback<PromptCallback.Params, PromptCallback.Action> {

    /** Parameters of the prompt dialog request. */
    interface Params {

        /** Engine-localized dialog title. */
        String title();

        /** Prompt message text passed to {@code prompt()}. */
        String message();

        /** Default input text, or an empty string if none was provided. */
        String text();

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

        /** Confirms the dialog and returns the given text to the page. */
        public void ok(String text) {
            respond(JsDialogResponse.ok(java.util.Objects.requireNonNull(text, "text")));
        }

        /** Cancels the dialog, returning {@code null} to the page. */
        public void cancel() {
            respond(JsDialogResponse.cancel());
        }
    }
}
