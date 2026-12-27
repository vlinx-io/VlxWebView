package io.vlinx.webview.browser.callback;

import io.vlinx.webview.callback.AsyncCallbackAction;
import java.util.function.Consumer;

/**
 * Invoked before reloading a page originally loaded via a POST request to decide whether to resubmit
 * the form data. Register with {@code browser.set(BeforeFormRepostCallback.class, ...)}; corresponds
 * to JxBrowser's {@code com.teamdev.jxbrowser.browser.callback.BeforeFormRepostCallback}.
 *
 * <p>Triggered by {@code Navigation.reloadAndCheckForRepost()} and
 * {@code reloadIgnoringCacheAndCheckForRepost()}; a plain {@code reload()} resubmits immediately
 * without prompting (matching JxBrowser 9.5.0). The callback runs on a dedicated callback thread and
 * may respond asynchronously from any thread. If no callback is registered, or if the callback throws
 * an exception without responding, it defaults to {@code cancel()}.
 */
public interface BeforeFormRepostCallback extends BrowserAsyncCallback<BeforeFormRepostCallback.Params, BeforeFormRepostCallback.Action> {

    /** Prompt strings localized in the engine UI language, matching Chromium's "Confirm Form Resubmission" dialog. */
    interface Params {
        /** Dialog title ({@code "Confirm Form Resubmission"} in English). */
        String title();

        /** Dialog body message. */
        String message();

        /** Label for the resubmit button ({@code "Continue"} in English). */
        String repostActionText();

        /** Label for the "Cancel" button. */
        String cancelActionText();
    }

    /** Callback response action; may only be invoked once. */
    final class Action extends AsyncCallbackAction<Boolean> {

        public Action(Consumer<Boolean> consumer) {
            super(consumer);
        }

        /** Resubmits the form data and reloads the page. */
        public void repost() {
            respond(Boolean.TRUE);
        }

        /** Cancels the reload. */
        public void cancel() {
            respond(Boolean.FALSE);
        }
    }
}
