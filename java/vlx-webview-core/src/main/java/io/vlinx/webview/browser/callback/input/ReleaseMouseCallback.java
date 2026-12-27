package io.vlinx.webview.browser.callback.input;

import io.vlinx.webview.browser.callback.BrowserSyncCallback;
import io.vlinx.webview.ui.event.MouseReleased;

/**
 * Synchronous callback invoked before a {@link MouseReleased} event is forwarded to the engine,
 * deciding whether to let it proceed or suppress it. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.browser.callback.input.ReleaseMouseCallback}.
 *
 * <p>Register via {@code browser.set(ReleaseMouseCallback.class, params -> ...)}. Both input forwarded
 * from UI components and calls to {@code browser.dispatch(...)} pass through this callback. It runs
 * synchronously on the thread delivering the input; <b>the input will not be sent until it returns</b>,
 * so return promptly. If the callback throws an exception or returns {@code null}, the event proceeds.
 */
public interface ReleaseMouseCallback extends BrowserSyncCallback<ReleaseMouseCallback.Params, ReleaseMouseCallback.Response> {

    /** Parameters of the callback invocation. */
    interface Params {

        MouseReleased event();
    }

    /** Callback decision for the mouse release event. */
    interface Response {

        /** Allows the event to proceed to the engine as usual. */
        static Response proceed() {
            return InputResponse.PROCEED;
        }

        /** Suppresses the event so the engine does not receive it. */
        static Response suppress() {
            return InputResponse.SUPPRESS;
        }
    }
}
