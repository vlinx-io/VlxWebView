package io.vlinx.webview.net;

import java.util.List;
import java.util.Map;

/**
 * Response metadata and headers received for a request. The response body is not included here;
 * subscribe on demand via {@link Network#observeBody(String...)}.
 *
 * @param status     HTTP status code, or {@code 0} if no connection was established
 * @param statusText HTTP status phrase, such as {@code OK}
 * @param mimeType   MIME type, such as {@code text/html}
 * @param charset    character set, such as {@code utf-8}, or empty if unspecified by the server
 * @param headers    response headers; header names may have multiple values (e.g., {@code Set-Cookie})
 */
public record NetResponse(int status,
                          String statusText,
                          String mimeType,
                          String charset,
                          Map<String, List<String>> headers) {

    /** Returns the first value of the specified response header (case-insensitive), or {@code null} if absent. */
    public String header(String name) {
        for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(name) && !entry.getValue().isEmpty()) {
                return entry.getValue().get(0);
            }
        }
        return null;
    }
}
