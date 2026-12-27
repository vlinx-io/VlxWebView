package io.vlinx.webview.net.proxy;

import io.vlinx.webview.net.ProxyConfig;

/** Proxy configuration that uses the operating system's proxy settings. */
public final class SystemProxyConfig implements io.vlinx.webview.net.proxy.ProxyConfig {
    private SystemProxyConfig() {}

    public static SystemProxyConfig newInstance() {
        return new SystemProxyConfig();
    }

    @Override public int mode() { return 0; }
}
