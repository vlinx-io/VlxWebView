package io.vlinx.webview.scheme;

import java.util.List;
import java.util.Map;

/**
 * A custom scheme request issued by a page.
 *
 * @param scheme  the custom scheme name, e.g. {@code "app"}
 * @param url     the full request URL, e.g. {@code "app://main/index.html"}
 * @param method  the HTTP method, typically {@code "GET"}
 * @param headers request headers; values are lists because multiple headers may share the same name
 * @param body    request body bytes; empty for {@code GET} requests and unsupported file-upload {@code POST} bodies
 */
public record SchemeRequest(String scheme,
                            String url,
                            String method,
                            Map<String, List<String>> headers,
                            byte[] body) {

    /** Returns the first value for header {@code name} (case-insensitive), or {@code null} if absent. */
    public String header(String name) {
        for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(name) && !entry.getValue().isEmpty()) {
                return entry.getValue().get(0);
            }
        }
        return null;
    }

    /** Returns the URL path component (e.g. {@code "/index.html"}), falling back to {@code "/"} if unparseable or empty. */
    public String path() {
        try {
            String path = java.net.URI.create(url).getPath();
            return path == null || path.isEmpty() ? "/" : path;
        } catch (IllegalArgumentException e) {
            return "/";
        }
    }
}
