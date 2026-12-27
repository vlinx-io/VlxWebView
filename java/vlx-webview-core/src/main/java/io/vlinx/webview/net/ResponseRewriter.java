package io.vlinx.webview.net;

/**
 * Full-response rewriter in Java, capable of modifying the status code, headers, and body of a
 * real network response.
 *
 * <p>Unlike standard interception callbacks that can only proceed, redirect, or synthesize a
 * response from scratch, {@code ResponseRewriter} provides the actual upstream response already
 * fetched so callers can inspect and modify it in place.
 *
 * <h2>Mechanism and Cost</h2>
 *
 * <p>For matching requests, the native host fetches the upstream response asynchronously without
 * blocking native threads, forwards the status, headers, and full body to Java, and delivers the
 * rewritten result to the page.
 *
 * <p>Trade-off: <b>the entire response body is buffered in memory and transferred across the
 * process boundary.</b> Enable it selectively via explicit URL patterns so non-matching requests
 * incur zero overhead. For simple substring replacements, prefer {@link ResponseReplaceRule},
 * which streams natively without copying bytes into Java.
 *
 * <p>Responses exceeding 12 MB bypass rewriting and are delivered unmodified (with a warning logged
 * to host {@code stderr}), respecting the 16 MB control-channel message limit. Large media or
 * archive downloads should not be routed through this rewriter.
 *
 * <p>Returning {@code null} leaves the original response unmodified.
 *
 * <p>Runs on the browser instance's event thread; the parked request does not block any native thread.
 */
@FunctionalInterface
public interface ResponseRewriter {

    /**
     * @param url      request URL
     * @param response original response status and headers
     * @param body     original response body bytes
     */
    RewrittenResponse rewrite(String url, NetResponse response, byte[] body);
}
