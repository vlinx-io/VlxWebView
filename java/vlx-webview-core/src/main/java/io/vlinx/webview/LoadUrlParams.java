package io.vlinx.webview;

import io.vlinx.webview.net.ByteData;
import io.vlinx.webview.net.FormData;
import io.vlinx.webview.net.HttpHeader;
import io.vlinx.webview.net.MultipartFormData;
import io.vlinx.webview.net.TextData;
import io.vlinx.webview.net.UploadData;
import io.vlinx.webview.net.UploadValues;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Parameterized URL navigation supporting custom HTTP headers and upload payloads (such as POST bodies).
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.navigation.LoadUrlParams} and is passed to
 * {@code navigation.loadUrl(LoadUrlParams)}.
 *
 * <p>{@code Content-Type} handling follows JxBrowser: {@link ByteData} defaults to
 * {@code application/octet-stream} and can be overridden via extra headers, whereas {@link TextData},
 * {@link FormData}, and {@link MultipartFormData} enforce their own {@code Content-Type} and ignore any
 * {@code Content-Type} supplied in extra headers.
 *
 * <p>Engine constraint: parameterized requests can only target a URL sharing the current page's origin unless
 * the current page is blank; otherwise CEF rejects the request (see {@code LoadRequest} in {@code cef_frame.h}).
 * Navigating to {@code "about:blank"} beforehand avoids this restriction.
 *
 * <p>Extension beyond JxBrowser: an explicit HTTP method can be specified via {@link Builder#method}.
 */
public final class LoadUrlParams {

    private final String url;
    private final String method;
    private final List<HttpHeader> extraHeaders;
    private final UploadData uploadData;

    private LoadUrlParams(Builder builder) {
        this.url = builder.url;
        this.method = builder.method;
        this.extraHeaders = List.copyOf(builder.headers);
        this.uploadData = builder.uploadData;
    }

    /** @throws IllegalArgumentException if {@code url} is empty or blank */
    public static Builder newBuilder(String url) {
        Objects.requireNonNull(url, "url");
        if (url.isBlank()) throw new IllegalArgumentException("URL must not be empty or blank");
        return new Builder(url);
    }

    public String url() {
        return url;
    }

    /** HTTP request method. Defaults to {@code POST} when upload data is present, or {@code GET} otherwise. */
    public String method() {
        return method != null ? method : (uploadData != null ? "POST" : "GET");
    }

    /** Optional upload payload. */
    public Optional<UploadData> uploadData() {
        return Optional.ofNullable(uploadData);
    }

    /** Extra HTTP request headers in insertion order. */
    public List<HttpHeader> extraHeaders() {
        return extraHeaders;
    }

    /** Effective headers sent on the wire, adding or replacing {@code Content-Type} according to upload data. <b>Internal use only.</b> */
    List<HttpHeader> effectiveHeaders() {
        if (uploadData == null) return extraHeaders;
        String forced = UploadValues.forcedContentType(uploadData);
        boolean userType = extraHeaders.stream().anyMatch(h -> h.name().equalsIgnoreCase("Content-Type"));
        List<HttpHeader> headers = new ArrayList<>();
        for (HttpHeader header : extraHeaders) {
            if (forced != null && header.name().equalsIgnoreCase("Content-Type")) continue;
            headers.add(header);
        }
        if (forced != null) headers.add(HttpHeader.of("Content-Type", forced));
        else if (!userType) headers.add(HttpHeader.of("Content-Type", "application/octet-stream"));
        return headers;
    }

    /** Encoded request body bytes sent on the wire (forms are encoded here). <b>Internal use only.</b> */
    Optional<byte[]> body() {
        return uploadData == null ? Optional.empty() : Optional.of(UploadValues.body(uploadData));
    }

    public static final class Builder {

        private final String url;
        private String method;
        private final List<HttpHeader> headers = new ArrayList<>();
        private UploadData uploadData;

        private Builder(String url) {
            this.url = url;
        }

        /** Sets the HTTP method (e.g. {@code PUT}). When omitted, defaults to {@code POST} with upload data or {@code GET} without. */
        public Builder method(String value) {
            this.method = value;
            return this;
        }

        /** Sets raw byte upload data; defaults to {@code application/octet-stream} unless overridden by an extra header. */
        public Builder uploadData(ByteData data) {
            this.uploadData = Objects.requireNonNull(data, "data");
            return this;
        }

        /** Sets {@code text/plain} upload data; any {@code Content-Type} in extra headers is ignored. */
        public Builder uploadData(TextData data) {
            this.uploadData = Objects.requireNonNull(data, "data");
            return this;
        }

        /** Sets URL-encoded form data; any {@code Content-Type} in extra headers is ignored. */
        public Builder uploadData(FormData data) {
            this.uploadData = Objects.requireNonNull(data, "data");
            return this;
        }

        /** Sets multipart form data; any {@code Content-Type} in extra headers is ignored. */
        public Builder uploadData(MultipartFormData data) {
            this.uploadData = Objects.requireNonNull(data, "data");
            return this;
        }

        /** Shorthand for {@code uploadData(ByteData.of(bytes))}. */
        public Builder uploadData(byte[] bytes) {
            return uploadData(ByteData.of(bytes));
        }

        /** Shorthand for {@code uploadData(TextData.of(text))}. */
        public Builder uploadText(String text) {
            return uploadData(TextData.of(text));
        }

        public Builder addExtraHeader(HttpHeader header) {
            headers.add(Objects.requireNonNull(header, "header"));
            return this;
        }

        /** Shorthand for {@code addExtraHeader(HttpHeader.of(name, value))}. */
        public Builder addExtraHeader(String name, String value) {
            return addExtraHeader(HttpHeader.of(name, value));
        }

        public LoadUrlParams build() {
            return new LoadUrlParams(this);
        }
    }
}
