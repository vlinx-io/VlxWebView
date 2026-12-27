package io.vlinx.webview.ui;

import java.util.Objects;

/** A font family name, such as {@code Courier New}. */
public record FontName(String value) {

    public FontName {
        Objects.requireNonNull(value);
        if (value.isBlank()) throw new IllegalArgumentException("Font family name must not be empty or blank");
    }

    public static FontName of(String value) {
        return new FontName(value);
    }
}
