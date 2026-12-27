package io.vlinx.webview.net;

/**
 * Handles HTTP authentication challenges. Corresponds to JxBrowser's {@code AuthenticateCallback}.
 *
 * <p>Returning {@code null} cancels authentication, leaving the server's 401 response page visible.
 *
 * <h2>Basic Authentication Only; Proxy Authentication Unsupported</h2>
 *
 * <p>CEF provides a dedicated authentication callback ({@code CefRequestHandler::GetAuthCredentials}),
 * but <b>it is never invoked in windowless (off-screen) rendering mode</b> -- verified on CEF 151
 * across top-level navigations, subframes, XHR, {@code fetch}, and proxy 407 challenges. Instead,
 * when the host receives a 401 response, it injects the credentials into an {@code Authorization}
 * header and instructs CEF to replay the modified request.
 *
 * <p>This approach has two limitations:
 *
 * <p><b>Digest and NTLM are not supported.</b> Both require multi-round challenge-response
 * handshakes and digest computations that cannot be satisfied by attaching a static header. When
 * either scheme is challenged, this handler is not invoked and the 401 response passes straight
 * through to the page.
 *
 * <p><b>Proxy authentication (407) is notification-only.</b> The handler is invoked with
 * {@link AuthChallenge#proxy()} set to {@code true}, but any returned credentials cannot be used:
 * adding a {@code Proxy-Authorization} header to a request has no effect because Chromium's network
 * stack strips it before transmission. Proxies requiring authentication must currently be replaced
 * with unauthenticated proxies.
 *
 * <p>In addition, {@link AuthChallenge#host()} on a proxy challenge reports the target origin server
 * rather than the proxy itself, because the proxy address is not exposed on this code path.
 *
 * <h2>Invocation Timing and Threading</h2>
 *
 * <p>Runs on the instance's event thread. <b>Return immediately; do not block on interactive user
 * input dialogs inside this handler.</b> Unlike other cross-process callbacks in VlxWebView, the
 * host <b>waits synchronously</b> for this reply on the browser process IO thread, so stalling here
 * slows down the entire network stack. The timeout is 10 seconds, after which authentication is
 * treated as cancelled.
 *
 * <p>Synchronous waiting is required here because authentication can only be performed inside CEF's
 * synchronous {@code OnResourceResponse} callback, which provides no asynchronous continuation mechanism.
 *
 * <p>In practice, the overhead is bounded by caching: credentials are cached by
 * {@code (proxy, host, port, realm)}, so a given realm is queried at most once per session.
 * Installing a new handler via {@link Network#setAuthHandler} clears the credential cache.
 */
@FunctionalInterface
public interface AuthHandler {

    AuthCredentials authenticate(AuthChallenge challenge);
}
