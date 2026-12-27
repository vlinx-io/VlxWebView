package io.vlinx.webview.net;

import java.util.Objects;
import java.util.Optional;

/** Parsed HTTP {@code Content-Type} header. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.net.ContentType}. */
public interface ContentType {

    /** @throws IllegalArgumentException if {@code mediaType} is empty or blank */
    static Builder newBuilder(String mediaType) {
        Objects.requireNonNull(mediaType, "mediaType");
        if (mediaType.isBlank()) throw new IllegalArgumentException("mediaType must not be empty or blank");
        return new Builder(mediaType);
    }

    /** Parses a raw {@code Content-Type} header value. <b>For internal use only.</b> */
    static ContentType parse(String header) {
        String[] parts = header == null ? new String[0] : header.split(";");
        String media = parts.length == 0 ? "" : parts[0].trim();
        String charset = null, boundary = null;
        for (int i = 1; i < parts.length; i++) {
            String part = parts[i].trim();
            int eq = part.indexOf('=');
            if (eq <= 0) continue;
            String key = part.substring(0, eq).trim().toLowerCase(java.util.Locale.ROOT);
            String value = part.substring(eq + 1).trim().replaceAll("^\"|\"$", "");
            if (key.equals("charset")) charset = value;
            else if (key.equals("boundary")) boundary = value;
        }
        return new ContentTypeValue(media, charset, boundary);
    }

    /** Returns the media type, such as {@code text/plain}. */
    String mediaType();

    Optional<String> charset();

    Optional<String> boundary();

    final class Builder {

        private final String mediaType;
        private String charset;
        private String boundary;

        private Builder(String mediaType) {
            this.mediaType = mediaType;
        }

        /** @throws IllegalArgumentException if {@code charset} is empty or blank */
        public Builder charset(String charset) {
            Objects.requireNonNull(charset, "charset");
            if (charset.isBlank()) throw new IllegalArgumentException("charset must not be empty or blank");
            this.charset = charset;
            return this;
        }

        /** @throws IllegalArgumentException if {@code boundary} is empty or blank */
        public Builder boundary(String boundary) {
            Objects.requireNonNull(boundary, "boundary");
            if (boundary.isBlank()) throw new IllegalArgumentException("boundary must not be empty or blank");
            this.boundary = boundary;
            return this;
        }

        public ContentType build() {
            return new ContentTypeValue(mediaType, charset, boundary);
        }
    }
}

/** Value implementation of {@link ContentType}; {@code toString()} formats it as an HTTP header value. */
record ContentTypeValue(String mediaType, String charsetValue, String boundaryValue) implements ContentType {

    /** Empty content type returned by manually constructed upload data prior to transmission (matches JxBrowser). */
    static final ContentType EMPTY = new ContentTypeValue("", null, null);

    @Override
    public Optional<String> charset() {
        return Optional.ofNullable(charsetValue);
    }

    @Override
    public Optional<String> boundary() {
        return Optional.ofNullable(boundaryValue);
    }

    @Override
    public String toString() {
        return mediaType + (charsetValue == null ? "" : "; charset=" + charsetValue)
                + (boundaryValue == null ? "" : "; boundary=" + boundaryValue);
    }
}
