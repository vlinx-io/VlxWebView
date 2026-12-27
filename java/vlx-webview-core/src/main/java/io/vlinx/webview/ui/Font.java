package io.vlinx.webview.ui;

import java.util.Objects;

/**
 * An installed system font. {@link #fontName()} is the font family name used in CSS and
 * {@code BrowserSettings}, while {@link #displayName()} is the localized display name.
 *
 * @param fontName    the font family name, such as {@code Helvetica Neue} or {@code PingFang SC}
 * @param displayName the localized display name
 */
public record Font(String fontName, String displayName) {

    public Font {
        Objects.requireNonNull(fontName);
        Objects.requireNonNull(displayName);
    }
}
