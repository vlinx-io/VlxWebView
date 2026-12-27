package io.vlinx.webview.net;

import io.vlinx.webview.Browser;

import java.util.Optional;

/**
 * Information about a URL request, corresponding to JxBrowser's
 * {@code com.teamdev.jxbrowser.net.UrlRequest}.
 *
 * <p>Difference from JxBrowser: {@code sslVersion()} is omitted because CEF does not expose the
 * negotiated TLS version.
 */
public interface UrlRequest {

    /** Request identifier. */
    interface Id {
        long value();
    }

    Id id();

    String url();

    /** HTTP request method, such as {@code GET} or {@code POST}. */
    String method();

    ResourceType resourceType();

    /** Total number of response body bytes received (after SSL decryption), or {@code 0} while the request is still in progress. */
    long totalBytesReceived();

    /** Total number of upload body bytes sent, or {@code 0} while the request is still in progress. */
    long totalBytesSent();

    /** Returns the browser that initiated this request, or empty if the browser has already been closed. */
    Optional<Browser> browser();
}
