package io.vlinx.webview.net.proxy;

import io.vlinx.webview.net.ProxyConfig;

/** Proxy configuration that automatically detects proxy settings (WPAD). */
public final class AutoDetectProxyConfig implements io.vlinx.webview.net.proxy.ProxyConfig {
    private AutoDetectProxyConfig() {}

    public static AutoDetectProxyConfig newInstance() {
        return new AutoDetectProxyConfig();
    }

    @Override public int mode() { return 2; }
}
