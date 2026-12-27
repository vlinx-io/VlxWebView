package io.vlinx.webview.net;

import java.util.concurrent.CompletableFuture;

/**
 * Two allowlists for HTTP authentication (NTLM, Negotiate/Kerberos).
 *
 * <p>The "server allowlist" determines which servers may use integrated authentication, and the
 * "delegate allowlist" determines which servers may receive Kerberos delegation tickets. Both are
 * comma-separated hostname lists supporting wildcards such as {@code *.example.com}. They map to
 * Chromium's {@code auth.server_allowlist} and {@code auth.negotiate_delegate_whitelist} preferences
 * and take effect immediately for subsequent requests.
 *
 * <p>Getters and setters are synchronous (matching JxBrowser); use the corresponding {@code *Async}
 * methods to avoid blocking.
 */
public final class HttpAuthPreferences {

    static final String SERVER_PREF = "auth.server_allowlist";
    static final String DELEGATE_PREF = "auth.negotiate_delegate_whitelist";

    private final Network network;

    HttpAuthPreferences(Network network) {
        this.network = network;
    }

    public String serverWhitelist() {
        return network.awaitNet(serverWhitelistAsync(), "server allowlist");
    }

    public void serverWhitelist(String value) {
        network.awaitNet(serverWhitelistAsync(value), "setting server allowlist");
    }

    public String delegateWhitelist() {
        return network.awaitNet(delegateWhitelistAsync(), "delegate allowlist");
    }

    public void delegateWhitelist(String value) {
        network.awaitNet(delegateWhitelistAsync(value), "setting delegate allowlist");
    }

    public CompletableFuture<String> serverWhitelistAsync() {
        return network.preference(SERVER_PREF);
    }

    public CompletableFuture<Void> serverWhitelistAsync(String value) {
        return network.preference(SERVER_PREF, value);
    }

    public CompletableFuture<String> delegateWhitelistAsync() {
        return network.preference(DELEGATE_PREF);
    }

    public CompletableFuture<Void> delegateWhitelistAsync(String value) {
        return network.preference(DELEGATE_PREF, value);
    }
}
