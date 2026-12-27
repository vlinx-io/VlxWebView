package io.vlinx.webview.net.proxy;

/**
 * Common marker interface for the five proxy configuration types.
 * Corresponds to {@code com.teamdev.jxbrowser.net.proxy.ProxyConfig} in JxBrowser.
 * Pass to {@link Proxy#config} to apply, or read back the active configuration via {@link Proxy#config()}.
 */
public interface ProxyConfig extends io.vlinx.webview.net.ProxyConfig {
}
