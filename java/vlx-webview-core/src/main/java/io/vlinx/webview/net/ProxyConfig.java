package io.vlinx.webview.net;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Objects;

/**
 * Proxy configuration modes, corresponding one-to-one with JxBrowser's {@code ProxyConfig}
 * implementations.
 *
 * <p>Backed by Chromium's {@code proxy} preference ({@code ProxyConfigDictionary}).
 *
 * <h2>Important Limitations</h2>
 *
 * <p><b>Chromium does not support username/password authentication for SOCKS proxies.</b> This is
 * an upstream Chromium limitation; use an HTTP proxy when proxy authentication is required.
 *
 * <p><b>Loopback addresses bypass proxies by default.</b> Chromium applies an implicit bypass rule
 * so {@code localhost} and {@code 127.0.0.1} always connect directly. Include {@code <-loopback>}
 * in the bypass list to remove that implicit rule and route loopback traffic through the proxy.
 */
public interface ProxyConfig {

    int mode();

    default String rules() {
        return "";
    }

    default String bypassList() {
        return "";
    }

    default String pacUrl() {
        return "";
    }

    /** Uses the operating system's proxy settings. This is the browser's default behavior. */
    static ProxyConfig system() {
        return new System();
    }

    /** Connects directly without a proxy, ignoring operating system settings. */
    static ProxyConfig direct() {
        return new Direct();
    }

    /** Automatically detects proxy settings via WPAD. Falls back to direct connection if no WPAD service is present, adding slight detection latency. */
    static ProxyConfig autoDetect() {
        return new AutoDetect();
    }

    /**
     * Uses custom proxy rules.
     *
     * @param rules      proxy rule string. For example, {@code "127.0.0.1:18888"} for all schemes,
     *                   {@code "http=host:port;https=host2:port2"} for per-scheme proxies, or
     *                   {@code "socks5://host:port"} for SOCKS
     * @param bypassList comma-separated list of hosts that bypass the proxy, such as
     *                   {@code "*.internal,<local>"}. Include {@code "<-loopback>"} to route
     *                   loopback addresses through the proxy
     */
    static ProxyConfig custom(String rules, String bypassList) {
        return new Custom(rules, bypassList);
    }

    static ProxyConfig custom(String rules) {
        return custom(rules, "");
    }

    /** Uses a PAC (Proxy Auto-Config) script at the given URL to determine proxy routing per request. */
    static ProxyConfig pacScript(String pacUrl) {
        return new PacScript(pacUrl);
    }

    record System() implements ProxyConfig {
        @Override
        public int mode() {
            return 0;
        }
    }

    record Direct() implements ProxyConfig {
        @Override
        public int mode() {
            return 1;
        }
    }

    record AutoDetect() implements ProxyConfig {
        @Override
        public int mode() {
            return 2;
        }
    }

    record Custom(String rules, String bypassList) implements ProxyConfig {
        public Custom {
            if (rules != null && rules.isBlank()) {
                throw new IllegalArgumentException("Proxy rules must not be empty or blank");
            }
        }
        @Override
        public int mode() {
            return 3;
        }
    }

    record PacScript(String pacUrl) implements ProxyConfig {
        public PacScript {
            Objects.requireNonNull(pacUrl, "pacUrl");
            if (pacUrl.isBlank()) {
                throw new IllegalArgumentException("PAC URL must not be empty or blank");
            }
            try {
                URI uri = new URI(pacUrl);
                boolean windowsPath = pacUrl.length() >= 3
                        && Character.isLetter(pacUrl.charAt(0)) && pacUrl.charAt(1) == ':'
                        && (pacUrl.charAt(2) == '/' || pacUrl.charAt(2) == '\\');
                if (!uri.isAbsolute() || windowsPath
                        || "file".equalsIgnoreCase(uri.getScheme())) {
                    throw new IllegalArgumentException("PAC requires a URL, not a local file path");
                }
            } catch (URISyntaxException invalid) {
                throw new IllegalArgumentException("Invalid PAC URL syntax", invalid);
            }
        }
        @Override
        public int mode() {
            return 4;
        }
    }
}
