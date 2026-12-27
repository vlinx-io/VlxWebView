package io.vlinx.webview.net;

import java.util.Objects;

/** Host name component of a network address. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.net.Host}. */
public interface Host {

    /** @throws IllegalArgumentException if {@code host} is empty or blank */
    static Host of(String host) {
        Objects.requireNonNull(host, "host");
        if (host.isBlank()) throw new IllegalArgumentException("host must not be empty or blank");
        return new HostPortValue.HostValue(host);
    }

    String value();
}
