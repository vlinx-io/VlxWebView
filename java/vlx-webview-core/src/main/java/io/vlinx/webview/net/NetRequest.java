package io.vlinx.webview.net;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * A network request initiated by a page.
 *
 * <p>Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.net.UrlRequest}.
 *
 * @param id           request identifier, constant throughout the request's lifecycle (including
 *                     across redirects). Assigned by Chromium and meaningful only within the same
 *                     browser instance. <b>May be negative</b>--navigation requests (the main document
 *                     in the address bar) use a separate ID space (e.g., {@code -3}), whereas subresources
 *                     like images and scripts use positive IDs. Check {@code id != 0} rather than {@code id > 0}
 *                     for validity
 * @param url          full request URL
 * @param method       HTTP method
 * @param initiator    origin (scheme + host) of the page that initiated the request, or empty if unavailable
 * @param resourceType type of resource requested (document, image, script, etc.)
 * @param navigation   whether this request is a navigation (updating the address bar)
 * @param download     whether this request is a download
 * @param headers      request headers; header names may have multiple values
 * @param uploadData   upload payload bytes; empty for GET requests and for file uploads (where CEF
 *                     provides file paths rather than inline byte contents)
 */
public record NetRequest(long id,
                         String url,
                         String method,
                         String initiator,
                         ResourceType resourceType,
                         boolean navigation,
                         boolean download,
                         Map<String, List<String>> headers,
                         byte[] uploadData) {

    /** Returns the first value of the specified request header (case-insensitive), or {@code null} if absent. */
    public String header(String name) {
        for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(name) && !entry.getValue().isEmpty()) {
                return entry.getValue().get(0);
            }
        }
        return null;
    }

    /** Decodes {@link #uploadData()} as a UTF-8 string. Callers should ensure the payload is textual. */
    public String uploadText() {
        return new String(uploadData, StandardCharsets.UTF_8);
    }
}
