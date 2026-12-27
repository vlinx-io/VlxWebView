package io.vlinx.webview.net.callback;

import io.vlinx.webview.Browser;
import io.vlinx.webview.callback.AsyncCallbackAction;
import io.vlinx.webview.net.AuthCredentials;
import io.vlinx.webview.net.HostPort;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Invoked when a request receives an authentication challenge and no cached credentials are available.
 * Register via {@code browser.network().set(AuthenticateCallback.class, ...)};
 * corresponds to {@code com.teamdev.jxbrowser.net.callback.AuthenticateCallback} in JxBrowser.
 *
 * <p>Once credentials are supplied, the same protection space (proxy status, host, port, and realm)
 * will not prompt again during the current session. If the callback throws an exception, the challenge
 * is canceled as if {@code cancel()} were called. The callback runs on a dedicated callback thread
 * and may respond asynchronously from any thread.
 *
 * <p><b>Differences from JxBrowser:</b> Only HTTP Basic authentication is supported; Digest and NTLM
 * challenges do not invoke this callback and pass the 401 response directly to the page. Proxy challenges
 * (407) invoke this callback with {@link Params#isProxy()} set to {@code true}, but supplied credentials
 * cannot be applied on that path. The host waits up to 10 seconds before canceling on timeout.
 * See {@link io.vlinx.webview.net.AuthHandler} for details.
 */
public interface AuthenticateCallback extends NetworkAsyncCallback<AuthenticateCallback.Params, AuthenticateCallback.Action> {

    /** Parameters of the authentication challenge. */
    interface Params {

        /** URL of the request requiring authentication. */
        String url();

        /** Authentication scheme, such as {@code basic}. */
        String scheme();

        /** Host and port requesting authentication. For proxy challenges, reports the target server because the proxy address is unavailable on this path. */
        HostPort hostPort();

        /** Whether the challenge comes from a proxy server. */
        boolean isProxy();

        /** Browser that initiated the request, or empty if already closed. */
        Optional<Browser> browser();
    }

    /** Action used to respond to the challenge (at most once). */
    final class Action extends AsyncCallbackAction<AuthCredentials> {

        public Action(Consumer<AuthCredentials> consumer) {
            super(consumer);
        }

        /** Authenticates using the given username and password. */
        public void authenticate(String userName, String password) {
            Objects.requireNonNull(userName, "userName");
            Objects.requireNonNull(password, "password");
            respond(AuthCredentials.of(userName, password));
        }

        /** Cancels authentication, allowing the server's 401 response page to be shown. */
        public void cancel() {
            respond(null);
        }
    }
}
