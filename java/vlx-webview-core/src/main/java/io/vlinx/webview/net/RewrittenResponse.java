package io.vlinx.webview.net;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A response rewritten in Java, allowing replacement of the status code, headers, and body.
 *
 * <p>Returned by {@link ResponseRewriter}.
 */
public record RewrittenResponse(int status,
                                String statusText,
                                String mimeType,
                                String charset,
                                Map<String, String> headers,
                                byte[] body) {

    public RewrittenResponse {
        headers = Map.copyOf(headers);
    }

    /**
     * Creates a rewritten response from the original response with only the body replaced.
     *
     * <p>For multi-valued headers in the original response (such as {@code Set-Cookie}), only the
     * first value is retained because rewritten headers use a single-value map. Use the canonical
     * {@link #RewrittenResponse constructor} for explicit header control.
     */
    public static RewrittenResponse withBody(NetResponse original, byte[] body) {
        Map<String, String> headers = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : original.headers().entrySet()) {
            if (!entry.getValue().isEmpty()) {
                headers.put(entry.getKey(), entry.getValue().get(0));
            }
        }
        return new RewrittenResponse(original.status(), original.statusText(),
                original.mimeType(), original.charset(), headers, body);
    }

    /** Creates a rewritten response from the original response with a UTF-8 encoded text body. */
    public static RewrittenResponse withText(NetResponse original, String text) {
        RewrittenResponse base = withBody(original, text.getBytes(StandardCharsets.UTF_8));
        // Default to utf-8 when the original response omitted a charset so multi-byte text is not decoded as ISO-8859-1.
        return base.charset().isEmpty() ? base.withCharset("utf-8") : base;
    }

    /** Adds or replaces a response header and returns a new instance. */
    public RewrittenResponse withHeader(String name, String value) {
        Map<String, String> merged = new LinkedHashMap<>(headers);
        merged.put(name, value);
        return new RewrittenResponse(status, statusText, mimeType, charset, merged, body);
    }

    /** Removes a response header (case-insensitive) and returns a new instance. */
    public RewrittenResponse withoutHeader(String name) {
        Map<String, String> merged = new LinkedHashMap<>(headers);
        merged.keySet().removeIf(key -> key.equalsIgnoreCase(name));
        return new RewrittenResponse(status, statusText, mimeType, charset, merged, body);
    }

    /** Returns a copy with a different HTTP status code. */
    public RewrittenResponse withStatus(int value) {
        return new RewrittenResponse(value, statusText, mimeType, charset, headers, body);
    }

    /** Returns a copy with a different charset. */
    public RewrittenResponse withCharset(String value) {
        return new RewrittenResponse(status, statusText, mimeType, value, headers, body);
    }
}
