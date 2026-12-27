package io.vlinx.webview.browser.callback.input;

import io.vlinx.webview.browser.callback.BrowserSyncCallback;
import io.vlinx.webview.ui.event.TouchCanceled;

/**
 * Intercepts a {@link TouchCanceled} event before it is forwarded to the engine, allowing the caller to
 * proceed or suppress it. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.browser.callback.input.CancelTouchCallback}.
 *
 * <p>Register with {@code browser.set(CancelTouchCallback.class, params -> ...)}. Both UI widget input
 * events and programmatic {@code browser.dispatch(...)} calls pass through this callback; it executes
 * synchronously on the thread dispatching the input, and <b>the event is held until the callback
 * returns</b>, so return promptly. If the callback throws an exception or returns {@code null}, it
 * defaults to {@code proceed()}.
 */
public interface CancelTouchCallback extends BrowserSyncCallback<CancelTouchCallback.Params, CancelTouchCallback.Response> {

    /** Parameters containing the intercepted event. */
    interface Params {

        TouchCanceled event();
    }

    /** Callback decision for the input event. */
    interface Response {

        /** Allows the event to be delivered to the engine as usual. */
        static Response proceed() {
            return InputResponse.PROCEED;
        }

        /** Suppresses the event so it is not delivered to the engine. */
        static Response suppress() {
            return InputResponse.SUPPRESS;
        }
    }
}
