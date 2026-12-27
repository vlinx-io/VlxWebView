package io.vlinx.webview.net.proxy;

import io.vlinx.webview.net.ProxyConfig;

/** Custom proxy configuration preserving explicit proxy rules and bypass exception strings. */
public final class CustomProxyConfig implements io.vlinx.webview.net.proxy.ProxyConfig {
    private final ProxyConfig.Custom value;

    private CustomProxyConfig(String rules, String exceptions) {
        value = new ProxyConfig.Custom(rules, exceptions);
    }

    public static CustomProxyConfig newInstance(String proxyRules) {
        return newInstance(proxyRules, "");
    }

    public static CustomProxyConfig newInstance(String proxyRules, String proxyExceptions) {
        return new CustomProxyConfig(proxyRules, proxyExceptions);
    }

    public String exceptions() { return value.bypassList(); }
    public String proxyRules() { return value.rules(); }

    @Override public int mode() { return value.mode(); }
    @Override public String rules() { return proxyRules(); }
    @Override public String bypassList() { return exceptions(); }
}
