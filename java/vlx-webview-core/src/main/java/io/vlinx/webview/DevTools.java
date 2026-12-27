package io.vlinx.webview;

/**
 * Chrome DevTools remote debugging endpoint details. Open {@link #url()} in an external browser
 * to inspect available targets and launch full Developer Tools.
 *
 * <p>When remote debugging is disabled, {@link #enabled()} returns {@code false} and the string
 * fields are empty. Enable remote debugging via {@link BrowserOptions.Builder#devToolsPort(int)}.
 *
 * @param port                 the actual listening port read back from {@code DevToolsActivePort}
 *                             (which may differ from the requested port if that port was already occupied)
 * @param url                  debugging page URL, e.g., {@code http://127.0.0.1:18761}
 * @param browserWebSocketPath browser-level CDP WebSocket endpoint path for direct CDP client connections
 */
public record DevTools(int port, String url, String browserWebSocketPath) {

    public boolean enabled() {
        return port > 0;
    }
}
