package io.vlinx.webview.net.proxy;

import io.vlinx.webview.net.ProxyConfig;

/** Proxy configuration that connects directly without using a proxy server. */
public final class DirectProxyConfig implements io.vlinx.webview.net.proxy.ProxyConfig {
    private DirectProxyConfig() {}

    public static DirectProxyConfig newInstance() {
        return new DirectProxyConfig();
    }

    @Override public int mode() { return 1; }
}
