package io.vlinx.webview.net;

import java.util.Objects;

/** An immutable HTTP header name and value; preserves case, whitespace, and duplicate headers. */
public final class HttpHeader {
    private final String name;
    private final String value;

    private HttpHeader(String name, String value) {
        this.name = name;
        this.value = value;
    }

    /** Creates a header with the given name and value. The name must not be empty or blank; the value may be empty. */
    public static HttpHeader of(String name, String value) {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(value, "value");
        if (name.isBlank()) {
            throw new IllegalArgumentException("HTTP header name must not be empty or blank");
        }
        return new HttpHeader(name, value);
    }

    public String name() {
        return name;
    }

    public String value() {
        return value;
    }

    @Override
    public String toString() {
        return name + ": " + value;
    }
}
