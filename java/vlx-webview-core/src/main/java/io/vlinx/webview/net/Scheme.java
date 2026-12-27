package io.vlinx.webview.net;

import java.util.Locale;
import java.util.Objects;

/**
 * A URL scheme name, such as {@code https} or {@code app}, corresponding to JxBrowser's
 * {@code com.teamdev.jxbrowser.net.Scheme}. Normalized to lowercase and compared by name.
 */
public interface Scheme {

    Scheme ABOUT = of("about");
    Scheme BLOB = of("blob");
    Scheme CHROME = of("chrome");
    Scheme DATA = of("data");
    Scheme FILE = of("file");
    Scheme HTTP = of("http");
    Scheme HTTPS = of("https");
    Scheme JAVASCRIPT = of("javascript");
    Scheme WS = of("ws");
    Scheme WSS = of("wss");

    /**
     * @throws NullPointerException     if {@code name} is {@code null}
     * @throws IllegalArgumentException if {@code name} is not a valid scheme name (must start with an ASCII letter followed by letters, digits, {@code +}, {@code -}, or {@code .})
     */
    static Scheme of(String name) {
        Objects.requireNonNull(name, "name");
        String lower = name.toLowerCase(Locale.ROOT);
        if (!lower.matches("[a-z][a-z0-9+.-]*")) {
            throw new IllegalArgumentException("not a valid scheme name: '" + name + "'");
        }
        return new SchemeValue(lower);
    }

    /** Returns the lowercase scheme name without {@code ://}. */
    String name();
}

record SchemeValue(String name) implements Scheme {
    @Override
    public String toString() {
        return name;
    }
}
