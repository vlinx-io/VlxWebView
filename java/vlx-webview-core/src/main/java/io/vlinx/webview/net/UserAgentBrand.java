package io.vlinx.webview.net;

import java.util.Objects;

/**
 * A single brand entry in User-Agent Client Hints (for example, {@code Chromium / 151}),
 * used together with {@link UserAgentData}.
 */
public record UserAgentBrand(String name, String version) {

    public UserAgentBrand {
        Objects.requireNonNull(name);
        Objects.requireNonNull(version);
    }

    public static UserAgentBrand create(String name, String version) {
        return new UserAgentBrand(name, version);
    }
}
