package io.vlinx.webview.net;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Streams a custom response for an intercepted URL request: create via
 * {@code params.newUrlRequestJob(options)} inside {@code InterceptUrlRequestCallback}, return
 * {@code Response.intercept(job)}, write response chunks via {@link #write(byte[])}, and finish
 * with {@link #complete()} or {@link #fail()}. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.net.UrlRequestJob}.
 *
 * <p>All three methods are thread-safe and may be called either before or after the callback
 * returns. The browser renders chunks incrementally as they arrive, without being constrained by
 * the single-message size limit.
 *
 * <p>Calling any method after {@code complete()} or {@code fail()} throws
 * {@link io.vlinx.webview.ObjectClosedException}.
 */
public interface UrlRequestJob {

    /** Identifier of this job. */
    Id id();

    /**
     * Writes a chunk of the response body.
     *
     * @throws NullPointerException if {@code data} is {@code null}
     * @throws io.vlinx.webview.ObjectClosedException if the job has already completed or failed
     */
    void write(byte[] data);

    /** Signals that the response body has been completely written and finishes the request successfully. */
    void complete();

    /** Fails the request, causing the page to treat it as a network error. */
    void fail();

    /** Job identifier. */
    interface Id {

        /** String representation of the job identifier (UUID). */
        String uuid();
    }

    /** Response status code and HTTP headers for the job. */
    interface Options {

        /**
         * @throws NullPointerException if {@code httpStatus} is {@code null}
         */
        static Builder newBuilder(HttpStatus httpStatus) {
            return new Builder(Objects.requireNonNull(httpStatus, "httpStatus"));
        }

        HttpStatus httpStatus();

        /**
         * Response headers in insertion order (duplicate header names allowed). MIME type and
         * charset are extracted from the {@code Content-Type} header, defaulting to
         * {@code application/octet-stream} when absent.
         */
        List<HttpHeader> httpHeaders();

        /** Builder for {@link Options}. */
        final class Builder {
            private final HttpStatus httpStatus;
            private final List<HttpHeader> headers = new ArrayList<>();

            private Builder(HttpStatus httpStatus) {
                this.httpStatus = httpStatus;
            }

            /**
             * Appends a response header.
             *
             * @throws NullPointerException if {@code httpHeader} is {@code null}
             */
            public Builder addHttpHeader(HttpHeader httpHeader) {
                headers.add(Objects.requireNonNull(httpHeader, "httpHeader"));
                return this;
            }

            public Options build() {
                return new JobOptionsValue(httpStatus, List.copyOf(headers));
            }
        }
    }
}

record JobOptionsValue(HttpStatus httpStatus, List<HttpHeader> httpHeaders) implements UrlRequestJob.Options { }

record JobIdValue(String uuid) implements UrlRequestJob.Id { }
