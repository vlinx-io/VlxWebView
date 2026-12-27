package io.vlinx.webview.net.callback;

import io.vlinx.webview.net.UrlRequest;

import java.util.Objects;

/**
 * Invoked before a URL request is sent, allowing it to proceed, redirect to another URL, or be canceled.
 * Corresponds to {@code com.teamdev.jxbrowser.net.callback.BeforeUrlRequestCallback} in JxBrowser.
 * If the callback throws an exception, {@code proceed()} is assumed.
 * Runs on a dedicated callback thread while the request remains paused until a response is returned.
 */
public interface BeforeUrlRequestCallback extends NetworkSyncCallback<BeforeUrlRequestCallback.Params, BeforeUrlRequestCallback.Response> {

    interface Params {
        UrlRequest urlRequest();
    }

    /** Result returned by the callback. */
    final class Response {

        private static final Response PROCEED = new Response(null, false);
        private static final Response CANCEL = new Response(null, true);

        private final String redirectUrl;
        private final boolean cancel;

        private Response(String redirectUrl, boolean cancel) {
            this.redirectUrl = redirectUrl;
            this.cancel = cancel;
        }

        /** Redirects the request to another URL. @throws IllegalArgumentException if {@code newUrl} is empty or blank */
        public static Response redirect(String newUrl) {
            Objects.requireNonNull(newUrl, "newUrl");
            if (newUrl.isBlank()) throw new IllegalArgumentException("URL must not be empty or blank");
            return new Response(newUrl, false);
        }

        /** Cancels the request. */
        public static Response cancel() {
            return CANCEL;
        }

        /** Proceeds with the request normally. */
        public static Response proceed() {
            return PROCEED;
        }

        /** <b>Internal use only.</b> */
        public String redirectUrl() {
            return redirectUrl;
        }

        /** <b>Internal use only.</b> */
        public boolean isCancel() {
            return cancel;
        }
    }
}
