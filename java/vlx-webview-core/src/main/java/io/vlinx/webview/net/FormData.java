package io.vlinx.webview.net;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Form data encoded as {@code application/x-www-form-urlencoded}. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.net.FormData}. Pass to {@code LoadUrlParams.Builder#uploadData(FormData)}
 * or {@link RequestOverride.Builder#uploadData(UploadData)}; encoding is performed when submitted
 * to the engine.
 *
 * <p>Matches JxBrowser: manually constructed form instances return an empty array from {@link #bytes()}.
 */
public final class FormData implements UploadData {

    /** A key-value form field pair. */
    public record Pair(String key, String value) {

        public Pair {
            Objects.requireNonNull(key);
            Objects.requireNonNull(value);
        }

        public static Pair of(String key, String value) {
            return new Pair(key, value);
        }
    }

    private final List<Pair> data;

    private FormData(List<Pair> data) {
        this.data = List.copyOf(data);
    }

    public static Builder newBuilder() {
        return new Builder();
    }

    public List<Pair> data() {
        return data;
    }

    /** Raw request bytes and {@code Content-Type} when captured from an actual request; {@code null} when built manually. */
    private byte[] requestBytes;
    private ContentType requestType;

    /** Associates this instance with an intercepted network request. <b>For internal use only.</b> */
    FormData associate(byte[] bytes, ContentType type) {
        this.requestBytes = bytes.clone();
        this.requestType = type;
        return this;
    }

    /** Returns the captured request bytes, or an empty array if constructed manually and not yet sent (matches JxBrowser). */
    @Override
    public byte[] bytes() {
        return requestBytes == null ? new byte[0] : requestBytes.clone();
    }

    /** {@code Content-Type} header value sent on the wire when submitted to the engine. <b>For internal use only.</b> */
    String wireContentType() {
        return "application/x-www-form-urlencoded";
    }

    /** URL-encoded bytes (e.g., {@code a=1&b=%E4%B8%AD}). <b>For internal use only</b>; called when passing data to the engine. */
    byte[] encode() {
        StringBuilder out = new StringBuilder();
        for (Pair pair : data) {
            if (out.length() > 0) {
                out.append('&');
            }
            out.append(URLEncoder.encode(pair.key(), StandardCharsets.UTF_8))
                    .append('=')
                    .append(URLEncoder.encode(pair.value(), StandardCharsets.UTF_8));
        }
        return out.toString().getBytes(StandardCharsets.US_ASCII);
    }

    /** Returns the request's {@code Content-Type}, or an empty content type if constructed manually (matches JxBrowser). */
    @Override
    public ContentType contentType() {
        return requestType == null ? ContentTypeValue.EMPTY : requestType;
    }

    public static final class Builder {

        private final List<Pair> data = new ArrayList<>();

        private Builder() {
        }

        public Builder addPair(Pair pair) {
            data.add(Objects.requireNonNull(pair));
            return this;
        }

        public FormData build() {
            return new FormData(data);
        }
    }
}
