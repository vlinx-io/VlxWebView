package io.vlinx.webview.net.proxy;

import io.vlinx.webview.net.ProxyConfig;

/** Proxy configuration backed by a PAC script URL; constructing an instance does not fetch the URL. */
public final class UrlProxyConfig implements io.vlinx.webview.net.proxy.ProxyConfig {
    private final ProxyConfig.PacScript value;

    private UrlProxyConfig(String pacUrl) {
        value = new ProxyConfig.PacScript(pacUrl);
    }

    public static UrlProxyConfig newInstance(String pacUrl) {
        return new UrlProxyConfig(pacUrl);
    }

    public String proxyAutoConfigFileUrl() { return value.pacUrl(); }

    @Override public int mode() { return value.mode(); }
    @Override public String pacUrl() { return proxyAutoConfigFileUrl(); }
}
