package io.vlinx.webview.net.callback;

import io.vlinx.webview.callback.SyncCallback;
import io.vlinx.webview.net.HttpHeader;
import io.vlinx.webview.net.UploadData;
import io.vlinx.webview.net.UrlRequest;
import io.vlinx.webview.net.UrlRequestJob;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Intercepts outgoing requests for a specific URL scheme so the application can supply a custom response.
 * Register via {@code EngineOptions.builder().addScheme(scheme, callback)};
 * corresponds to {@code com.teamdev.jxbrowser.net.callback.InterceptUrlRequestCallback} in JxBrowser.
 *
 * <p>Supported schemes include {@code http}, {@code https}, and custom schemes (which are automatically
 * registered with the engine). The callback runs on a dedicated callback thread while the request blocks
 * until a response is returned. Throwing an exception or returning {@code null} is treated as
 * {@link Response#proceed()}.
 *
 * <p><b>Difference from JxBrowser:</b> Returning {@code proceed()} for a custom scheme results in a 404 response.
 */
public interface InterceptUrlRequestCallback extends SyncCallback<InterceptUrlRequestCallback.Params, InterceptUrlRequestCallback.Response> {

    /** Parameters of the intercepted request. */
    interface Params {

        UrlRequest urlRequest();

        /** Request body, or empty if the request has no body. */
        Optional<UploadData> uploadData();

        /** Request headers in the order provided by the engine. */
        List<HttpHeader> httpHeaders();

        /**
         * Creates a job for supplying a custom response to this request.
         * Must still be returned via {@link Response#intercept(UrlRequestJob)} to take effect.
         *
         * @throws NullPointerException if {@code options} is {@code null}
         */
        UrlRequestJob newUrlRequestJob(UrlRequestJob.Options options);
    }

    /** Decision on how to handle the request. */
    final class Response {
        private static final Response PROCEED = new Response(null);
        private final UrlRequestJob job;

        private Response(UrlRequestJob job) {
            this.job = job;
        }

        /** Proceeds with default loading by the engine. */
        public static Response proceed() {
            return PROCEED;
        }

        /**
         * Intercepts the request and responds using the given job.
         *
         * @throws NullPointerException if {@code job} is {@code null}
         */
        public static Response intercept(UrlRequestJob job) {
            return new Response(Objects.requireNonNull(job, "job"));
        }

        /** Intercepting job, or empty when {@code proceed()} was chosen. */
        public Optional<UrlRequestJob> job() {
            return Optional.ofNullable(job);
        }
    }
}
