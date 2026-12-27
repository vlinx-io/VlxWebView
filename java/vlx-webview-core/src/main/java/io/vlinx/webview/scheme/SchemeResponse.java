package io.vlinx.webview.scheme;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Response to a custom scheme request.
 *
 * <p><b>Delivered in full without streaming.</b> The entire payload in {@link #body()} is sent back
 * to the host in a single control-plane message. Because single control-plane messages are capped
 * at 16 MiB, larger payloads will be rejected and surface as a load failure in the page.
 */
public record SchemeResponse(int status, String mimeType, Map<String, String> headers, byte[] body) {

    public SchemeResponse {
        headers = Map.copyOf(headers);
    }

    /** Creates a 200 OK {@code text/html} UTF-8 response. */
    public static SchemeResponse html(String html) {
        return of(200, "text/html", html.getBytes(StandardCharsets.UTF_8));
    }

    /** Creates a 200 OK {@code text/plain} UTF-8 response. */
    public static SchemeResponse text(String text) {
        return of(200, "text/plain", text.getBytes(StandardCharsets.UTF_8));
    }

    /** Creates a response with the specified HTTP status code, MIME type, and raw body bytes. */
    public static SchemeResponse of(int status, String mimeType, byte[] body) {
        return new SchemeResponse(status, mimeType, new LinkedHashMap<>(), body);
    }

    /** Creates an empty 404 Not Found response (matching the host's fallback when a handler returns {@code null}). */
    public static SchemeResponse notFound() {
        return of(404, "text/plain", new byte[0]);
    }

    /** Returns a new response copy with the specified HTTP header added or replaced. */
    public SchemeResponse withHeader(String name, String value) {
        Map<String, String> merged = new LinkedHashMap<>(headers);
        merged.put(name, value);
        return new SchemeResponse(status, mimeType, merged, body);
    }
}
