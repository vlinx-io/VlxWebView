package io.vlinx.webview.browser.callback;

import io.vlinx.webview.callback.AsyncCallbackAction;

import java.util.function.Consumer;

/**
 * Invoked when a page attempts to open an external application URL (such as {@code mailto:} or a
 * custom URI scheme). Register with {@code browser.set(OpenExternalAppCallback.class, ...)};
 * corresponds to JxBrowser's {@code com.teamdev.jxbrowser.browser.callback.OpenExternalAppCallback}.
 *
 * <p>The four text fields in {@link Params} provide Chromium's English confirmation dialog strings and
 * can be displayed directly in a prompt. If the callback throws an exception, it defaults to
 * {@code cancel()}. When no callback is registered, external links are not opened.
 *
 * <p><b>Difference from JxBrowser:</b> the target application name is currently resolved only on macOS;
 * when unavailable, the URI scheme name (e.g. {@code mailto}) is used instead.
 */
public interface OpenExternalAppCallback extends BrowserAsyncCallback<OpenExternalAppCallback.Params, OpenExternalAppCallback.Action> {

    /** Parameters of the external application launch request. */
    interface Params {

        /** Confirmation dialog title, e.g. {@code "Open Mail?"}. */
        String title();

        /** Confirmation dialog message, e.g. {@code "http://example.com wants to open this application."}. */
        String message();

        /** Label for the "Open" button, e.g. {@code "Open Mail"}. */
        String openActionText();

        /** Label for the "Cancel" button. */
        String cancelActionText();

        /** External URL to open. */
        String url();
    }

    /** Callback response action; may only be invoked once. */
    final class Action extends AsyncCallbackAction<Boolean> {

        public Action(Consumer<Boolean> consumer) {
            super(consumer);
        }

        /** Opens the URL using the operating system's default handler, launching the application if needed. */
        public void open() {
            respond(true);
        }

        /** Cancels launching the external application. */
        public void cancel() {
            respond(false);
        }
    }
}
