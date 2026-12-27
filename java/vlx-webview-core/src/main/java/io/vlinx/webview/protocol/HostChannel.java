package io.vlinx.webview.protocol;

import java.util.concurrent.CompletableFuture;

/**
 * Transport channel between feature packages and the native host. Implemented by
 * {@link io.vlinx.webview.Browser} so feature packages depend only on this interface rather than
 * introducing circular dependencies on {@code Browser}.
 *
 * <p>The {@code net} and {@code dom} packages each define an earlier transport interface of the
 * same shape ({@code NetTransport} and {@code DomTransport}); all newer feature packages use this
 * shared interface.
 */
public interface HostChannel {

    /**
     * Sends a request message; the returned future completes when the response with the matching
     * request ID arrives.
     *
     * <p>The response may be {@code OK}, {@code ERROR}, or a request-specific result type; callers
     * inspect {@link Message#type()} accordingly.
     */
    CompletableFuture<Message> send(int type, byte[] body);
}
