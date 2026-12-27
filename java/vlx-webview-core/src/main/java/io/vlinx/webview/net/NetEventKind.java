package io.vlinx.webview.net;

/**
 * Four observation points in a request's lifecycle. Subscribe to the desired kinds via
 * {@link Network#observe}.
 *
 * <p>Response body chunks are configured separately by URL pattern via
 * {@link Network#observeBody(String...)}.
 */
public enum NetEventKind {

    /** Request is about to be sent. */
    REQUEST_STARTED(1),
    /** Response headers have been received. */
    RESPONSE_STARTED(1 << 1),
    /** Server responded with a redirect. */
    REDIRECTED(1 << 2),
    /** Request finished (succeeded, canceled, or failed). */
    COMPLETED(1 << 3);

    private final int bit;

    NetEventKind(int bit) {
        this.bit = bit;
    }

    public int bit() {
        return bit;
    }
}
