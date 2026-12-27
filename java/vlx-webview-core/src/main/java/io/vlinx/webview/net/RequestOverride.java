package io.vlinx.webview.net;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Modifications applied to a request before proceeding. Unset fields remain unchanged.
 *
 * <p>Overriding the URL redirects the browser; the redirected hop is processed as a new request
 * (including invoking the interceptor again), so <b>ensure rewrite rules have a termination
 * condition to avoid redirect loops</b>.
 *
 * <pre>{@code
 * RequestOverride.builder()
 *         .header("X-Vlx", "1")
 *         .removeHeader("Referer")
 *         .build();
 * }</pre>
 */
public record RequestOverride(String url,
                              String method,
                              Map<String, String> setHeaders,
                              List<String> removeHeaders,
                              byte[] uploadData) {

    public RequestOverride {
        setHeaders = Map.copyOf(setHeaders);
        removeHeaders = List.copyOf(removeHeaders);
    }

    public static Builder builder() {
        return new Builder();
    }

    /** Creates an override that only changes the request URL. */
    public static RequestOverride toUrl(String url) {
        return builder().url(url).build();
    }

    public static final class Builder {
        private String url = "";
        private String method = "";
        private final Map<String, String> setHeaders = new LinkedHashMap<>();
        private final List<String> removeHeaders = new ArrayList<>();
        private byte[] uploadData;

        /** Replaces the request URL, causing the browser to redirect. */
        public Builder url(String value) {
            this.url = value;
            return this;
        }

        /** Replaces the HTTP method (for example, changing GET to POST). */
        public Builder method(String value) {
            this.method = value;
            return this;
        }

        /** Sets a request header, replacing any existing header with the same name (case-insensitive). */
        public Builder header(String name, String value) {
            setHeaders.put(name, value);
            return this;
        }

        /** Removes a request header (case-insensitive). */
        public Builder removeHeader(String name) {
            removeHeaders.add(name);
            return this;
        }

        /** Replaces the upload payload bytes. Pass an empty array to clear the payload. */
        public Builder uploadData(byte[] value) {
            this.uploadData = value;
            return this;
        }

        /**
         * Replaces the upload payload using a JxBrowser-compatible {@link UploadData} instance.
         * Form types are encoded here and update the {@code Content-Type} header accordingly
         * ({@link ByteData} without an explicit type leaves {@code Content-Type} untouched).
         */
        public Builder uploadData(UploadData data) {
            java.util.Objects.requireNonNull(data, "data");
            String type = UploadValues.forcedContentType(data);
            if (type != null) header("Content-Type", type);
            return uploadData(UploadValues.body(data));
        }

        /** Replaces the upload payload with a UTF-8 encoded string. */
        public Builder uploadText(String value) {
            return uploadData(value.getBytes(StandardCharsets.UTF_8));
        }

        public RequestOverride build() {
            return new RequestOverride(url, method, setHeaders, removeHeaders, uploadData);
        }
    }
}
