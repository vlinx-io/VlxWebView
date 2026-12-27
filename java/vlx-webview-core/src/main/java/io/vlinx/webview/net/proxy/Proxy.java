package io.vlinx.webview.net.proxy;

import io.vlinx.webview.net.Network;
import java.util.Objects;

/**
 * Proxy settings for a browser instance, accessed via {@code browser.network().proxy()}.
 * Corresponds to {@code com.teamdev.jxbrowser.net.proxy.Proxy} in JxBrowser.
 * Changes take effect immediately without reloading.
 *
 * <p>Note that Chromium bypasses proxies for loopback addresses by default; include {@code <-loopback>}
 * in the proxy bypass list if {@code 127.0.0.1} traffic should also go through the proxy.
 *
 * <p>Differences from JxBrowser: JxBrowser attaches proxy settings to a {@code Profile}, whereas here
 * they are accessed via each browser's {@code Network}; {@link #config()} returns the most recently
 * applied configuration (the underlying engine does not expose a read-back API for active proxy state),
 * defaulting to {@link SystemProxyConfig} if none has been set.
 */
public final class Proxy implements io.vlinx.webview.profile.ProfileService {

    /** Owning profile; see {@link io.vlinx.webview.profile.ProfileService}. */
    private volatile io.vlinx.webview.profile.Profile owningProfile;

    @Override
    public io.vlinx.webview.profile.Profile profile() {
        return owningProfile;
    }

    /** Sets the owning profile. <b>Internal use only.</b> */
    public void profile(io.vlinx.webview.profile.Profile profile) {
        this.owningProfile = profile;
    }


    private final Network network;

    /** <b>Internal use only</b>; constructed by {@code Network}. */
    public Proxy(Network network) {
        this.network = Objects.requireNonNull(network, "network");
    }

    /** Returns a new instance representing the current proxy configuration. */
    public ProxyConfig config() {
        io.vlinx.webview.net.ProxyConfig current = network.currentProxy();
        return switch (current.mode()) {
            case 1 -> DirectProxyConfig.newInstance();
            case 2 -> AutoDetectProxyConfig.newInstance();
            case 3 -> CustomProxyConfig.newInstance(current.rules(), current.bypassList());
            case 4 -> UrlProxyConfig.newInstance(current.pacUrl());
            default -> SystemProxyConfig.newInstance();
        };
    }

    /** Uses automatic proxy detection (WPAD). */
    public void config(AutoDetectProxyConfig config) {
        apply(config);
    }

    /** Uses custom proxy rules. */
    public void config(CustomProxyConfig config) {
        apply(config);
    }

    /** Connects directly without a proxy. */
    public void config(DirectProxyConfig config) {
        apply(config);
    }

    /** Uses the operating system's proxy settings. */
    public void config(SystemProxyConfig config) {
        apply(config);
    }

    /** Uses a PAC (Proxy Auto-Config) script URL. */
    public void config(UrlProxyConfig config) {
        apply(config);
    }

    private void apply(ProxyConfig config) {
        Objects.requireNonNull(config, "config");
        network.awaitInternal(network.setProxy(config), "set proxy");
    }
}
