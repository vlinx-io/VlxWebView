package io.vlinx.webview.net.callback;

import io.vlinx.webview.net.Cookie;

/**
 * Controls whether a cookie received in an HTTP response should be stored.
 * Corresponds to {@code com.teamdev.jxbrowser.net.callback.CanSetCookieCallback} in JxBrowser.
 * If the callback throws an exception, {@code can()} is assumed. Executes synchronously while the
 * network thread waits up to 10 seconds, defaulting to allowing the cookie on timeout.
 */
public interface CanSetCookieCallback extends NetworkSyncCallback<CanSetCookieCallback.Params, CanSetCookieCallback.Response> {

    interface Params {
        /** URL of the request associated with the response. */
        String url();

        /** Cookie to be stored. */
        Cookie cookie();
    }

    final class Response {
        private static final Response CAN = new Response(true);
        private static final Response CANNOT = new Response(false);
        private final boolean allow;

        private Response(boolean allow) {
            this.allow = allow;
        }

        /** Allows storing the cookie. */
        public static Response can() {
            return CAN;
        }

        /** Blocks storing the cookie. */
        public static Response cannot() {
            return CANNOT;
        }

        /** <b>Internal use only.</b> */
        public boolean allows() {
            return allow;
        }
    }
}
