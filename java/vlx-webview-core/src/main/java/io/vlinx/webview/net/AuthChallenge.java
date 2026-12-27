package io.vlinx.webview.net;

/**
 * An authentication challenge issued by a target server or proxy.
 *
 * <p>Corresponds to JxBrowser's {@code AuthenticateCallback.Params}.
 *
 * @param originUrl the URL that triggered the authentication challenge
 * @param proxy     {@code true} if authentication is requested by a proxy rather than the origin
 *                  server; handle the two separately so origin credentials are never sent to a proxy
 * @param host      the challenging host name
 * @param port      the challenging port
 * @param realm     the authentication realm used by the server to distinguish protected areas on
 *                  the same site; may be empty
 * @param scheme    the authentication scheme (e.g., {@code basic}, {@code digest}, {@code ntlm});
 *                  may be empty
 */
public record AuthChallenge(String originUrl,
                            boolean proxy,
                            String host,
                            int port,
                            String realm,
                            String scheme) {
}
