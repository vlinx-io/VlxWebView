package io.vlinx.webview.net.callback;

import io.vlinx.webview.net.HttpHeader;
import io.vlinx.webview.net.UrlRequest;

import java.util.List;
import java.util.Objects;

/**
 * Invoked before request headers are sent, allowing the entire header list to be replaced.
 * Corresponds to {@code com.teamdev.jxbrowser.net.callback.BeforeStartTransactionCallback} in JxBrowser.
 * If the callback throws an exception, {@code proceed()} is assumed.
 *
 * <p>Difference from JxBrowser: headers added at a later stage by the engine (such as {@code Cookie}
 * and {@code Accept-Encoding}) are not present in the list passed to this callback.
 */
public interface BeforeStartTransactionCallback
        extends NetworkSyncCallback<BeforeStartTransactionCallback.Params, BeforeStartTransactionCallback.Response> {

    interface Params {
        UrlRequest urlRequest();

        List<HttpHeader> httpHeaders();
    }

    final class Response {

        private static final Response PROCEED = new Response(null);

        private final List<HttpHeader> headers;

        private Response(List<HttpHeader> headers) {
            this.headers = headers;
        }

        /** Replaces the request headers with the given list. */
        public static Response override(List<HttpHeader> httpHeaders) {
            return new Response(List.copyOf(Objects.requireNonNull(httpHeaders, "httpHeaders")));
        }

        /** Proceeds without modifying the request headers. */
        public static Response proceed() {
            return PROCEED;
        }

        /** <b>Internal use only:</b> replacement headers, or {@code null} if unchanged. */
        public List<HttpHeader> headers() {
            return headers;
        }
    }
}
