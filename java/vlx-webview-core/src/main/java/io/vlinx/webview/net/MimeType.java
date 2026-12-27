package io.vlinx.webview.net;

import java.util.Objects;

/** Media type of a resource, corresponding to JxBrowser's {@code com.teamdev.jxbrowser.net.MimeType}. */
public interface MimeType {

    /** @throws IllegalArgumentException if the value is empty or blank */
    static MimeType of(String value) {
        Objects.requireNonNull(value, "value");
        if (value.isBlank()) throw new IllegalArgumentException("Media type must not be empty or blank");
        return new MimeTypeValue(value);
    }

    /** Returns the media type string, such as {@code text/plain} or {@code application/pdf}. */
    String value();

    /** Wraps a value reported by the engine, which may be empty if the server omitted the type. <b>Internal use only</b>. */
    static MimeType fromEngine(String value) {
        return new MimeTypeValue(value == null ? "" : value);
    }
}

/** Value-based implementation of {@link MimeType}, compared by value. */
record MimeTypeValue(String value) implements MimeType {
    @Override
    public String toString() {
        return value;
    }
}
