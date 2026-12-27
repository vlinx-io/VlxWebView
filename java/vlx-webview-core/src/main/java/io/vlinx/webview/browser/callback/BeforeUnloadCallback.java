package io.vlinx.webview.browser.callback;

import io.vlinx.webview.callback.AsyncCallbackAction;
import io.vlinx.webview.dialog.JsDialogResponse;

import java.util.function.Consumer;

/**
 * Invoked when a page with an {@code onbeforeunload} handler is about to be unloaded or reloaded.
 * Register with {@code browser.set(BeforeUnloadCallback.class, (params, tell) -> ...)}; corresponds to
 * JxBrowser's {@code com.teamdev.jxbrowser.browser.callback.BeforeUnloadCallback}. If the callback
 * throws an exception, it defaults to {@code leave()}.
 */
public interface BeforeUnloadCallback extends BrowserAsyncCallback<BeforeUnloadCallback.Params, BeforeUnloadCallback.Action> {

    /** Parameters of the before-unload confirmation dialog. */
    interface Params {

        /** Engine-localized dialog title ({@code "Leave site?"} or {@code "Reload site?"}). */
        String title();

        /** Engine-localized prompt message. */
        String message();

        /** Localized label for the "Stay" button. */
        String stayActionText();

        /** Localized label for the "Leave" (or "Reload") button. */
        String leaveActionText();

        /** Returns {@code true} if the navigation is a page reload rather than navigating away. */
        boolean isReload();
    }

    /** Callback response action; may only be invoked once. */
    final class Action extends AsyncCallbackAction<JsDialogResponse> {

        public Action(Consumer<JsDialogResponse> consumer) {
            super(consumer);
        }

        /** Cancels the navigation and stays on the current page. */
        public void stay() {
            respond(JsDialogResponse.stay());
        }

        /** Proceeds with leaving or reloading the page. */
        public void leave() {
            respond(JsDialogResponse.leave());
        }
    }
}
