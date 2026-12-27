package io.vlinx.webview.net;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A synthetic response constructed in Java. Returning one means taking over the request locally
 * without hitting the network.
 *
 * <p>Corresponds to JxBrowser's {@code UrlRequestJob}. Built on the same mechanism as custom
 * schemes ({@code app://}), extended to {@code http} and {@code https}.
 *
 * <p><b>Delivered all at once (non-streaming).</b> The entire payload is sent back to the host in
 * {@link #body()}, subject to the 16 MB single-message limit on the control channel.
 */
public record InterceptedResponse(int status,
                                  String statusText,
                                  String mimeType,
                                  String charset,
                                  Map<String, String> headers,
                                  byte[] body) {

    public InterceptedResponse {
        headers = Map.copyOf(headers);
    }

    /** Creates a 200 HTML response encoded in UTF-8. */
    public static InterceptedResponse html(String html) {
        return of(200, "text/html", html.getBytes(StandardCharsets.UTF_8));
    }

    /** Creates a 200 plain-text response encoded in UTF-8. */
    public static InterceptedResponse text(String text) {
        return of(200, "text/plain", text.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Creates a response with arbitrary content, specifying the status code and MIME type.
     * Defaults to the {@code utf-8} charset.
     *
     * <p>The charset must be specified explicitly rather than relying solely on {@code mimeType}.
     * Otherwise the browser falls back to ISO-8859-1 and decodes multi-byte UTF-8 text as mojibake.
     */
    public static InterceptedResponse of(int status, String mimeType, byte[] body) {
        return new InterceptedResponse(status, "", mimeType, "utf-8", new LinkedHashMap<>(), body);
    }

    /** Returns a copy with a different charset. Pass an empty string for binary payloads (such as images). */
    public InterceptedResponse withCharset(String value) {
        return new InterceptedResponse(status, statusText, mimeType, value, headers, body);
    }

    /** Adds a response header and returns a new response instance. */
    public InterceptedResponse withHeader(String name, String value) {
        Map<String, String> merged = new LinkedHashMap<>(headers);
        merged.put(name, value);
        return new InterceptedResponse(status, statusText, mimeType, charset, merged, body);
    }

    /** Returns a copy with a custom status phrase (e.g., something other than {@code OK} for 200). */
    public InterceptedResponse withStatusText(String value) {
        return new InterceptedResponse(status, value, mimeType, charset, headers, body);
    }
}
