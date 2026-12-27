package io.vlinx.webview.net;

/**
 * Network lifecycle events. Register a listener via {@link Network#addObserver},
 * <b>after declaring which event kinds to subscribe to</b> via {@link Network#observe}.
 *
 * <p>No events are pushed unless explicitly subscribed. This is intentional: a complex page can
 * trigger hundreds of requests with multiple events each, so forwarding everything unconditionally
 * across the process boundary would be wasteful.
 */
public sealed interface NetEvent {

    /** Returns the ID of the request this event belongs to. */
    long requestId();

    /**
     * Fired when a request is about to be sent. Corresponds to JxBrowser's {@code RequestStarted}.
     *
     * <p>Emitted once for each hop of a redirect chain: once for the original URL, and once again
     * for each redirected URL.
     */
    record RequestStarted(NetRequest request) implements NetEvent {
        @Override
        public long requestId() {
            return request.id();
        }
    }

    /**
     * Emitted by the current implementation when response headers are received, before reading
     * the response body begins.
     *
     * <p>Note that this differs from JxBrowser's {@code ResponseStarted}, which fires when the
     * first byte of the response body arrives.
     */
    record ResponseStarted(long requestId, String url, NetResponse response) implements NetEvent {
    }

    /**
     * Fired when the server responds with a redirect. Corresponds to JxBrowser's {@code RequestRedirected}.
     *
     * @param newUrl the target URL of the redirect
     */
    record RequestRedirected(long requestId, String url, String newUrl, NetResponse response)
            implements NetEvent {
    }

    /**
     * Fired when a chunk of the response body arrives. <b>Requires separate subscription</b> via
     * {@link Network#observeBody(String...)}. Corresponds to JxBrowser's {@code ResponseBytesReceived}.
     *
     * @param last {@code true} if this is a trailing empty chunk. <b>Do not rely on this as the sole
     *             completion signal</b>--CEF does not guarantee it will always be emitted; use
     *             {@link RequestCompleted} for reliable completion detection
     */
    record ResponseBytes(long requestId, String url, byte[] data, boolean last)
            implements NetEvent {
    }

    /**
     * Fired when a request finishes, whether successfully or with an error. Corresponds to
     * JxBrowser's {@code RequestCompleted}.
     *
     * @param receivedContentLength actual number of response body bytes read
     * @param sentContentLength     number of upload body bytes sent, corresponding to JxBrowser's
     *                              {@code UrlRequest.totalBytesSent()}. Counts only the request body
     *                              (excluding headers); {@code 0} for GET requests, or file size for
     *                              file uploads
     */
    record RequestCompleted(long requestId,
                            String url,
                            RequestStatus status,
                            long receivedContentLength,
                            long sentContentLength,
                            NetResponse response,
                            int errorCode) implements NetEvent {
        /** Legacy constructor without an error code; defaults {@code errorCode} to {@code 0} (success). */
        public RequestCompleted(long requestId, String url, RequestStatus status, long receivedContentLength,
                                long sentContentLength, NetResponse response) {
            this(requestId, url, status, receivedContentLength, sentContentLength, response, 0);
        }
    }
}
