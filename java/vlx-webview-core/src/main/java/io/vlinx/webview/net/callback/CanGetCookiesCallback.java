package io.vlinx.webview.net.callback;

import io.vlinx.webview.net.Cookie;

import java.util.List;

/**
 * Controls whether cookies may be sent with an outgoing request.
 * Corresponds to {@code com.teamdev.jxbrowser.net.callback.CanGetCookiesCallback} in JxBrowser.
 * If the callback throws an exception, {@code can()} is assumed.
 *
 * <p>Differences from JxBrowser: the engine queries cookies one at a time, so {@link Params#cookies()}
 * contains a single cookie per invocation; the callback executes synchronously while the network thread
 * waits up to 10 seconds, defaulting to allowing the cookie on timeout.
 */
public interface CanGetCookiesCallback extends NetworkSyncCallback<CanGetCookiesCallback.Params, CanGetCookiesCallback.Response> {

    interface Params {
        /** Request URL. */
        String url();

        /** Cookies about to be sent with the request. */
        List<Cookie> cookies();
    }

    final class Response {
        private static final Response CAN = new Response(true);
        private static final Response CANNOT = new Response(false);
        private final boolean allow;

        private Response(boolean allow) {
            this.allow = allow;
        }

        /** Allows sending the cookies. */
        public static Response can() {
            return CAN;
        }

        /** Blocks sending the cookies. */
        public static Response cannot() {
            return CANNOT;
        }

        /** <b>Internal use only.</b> */
        public boolean allows() {
            return allow;
        }
    }
}
