package io.vlinx.webview.browser.callback;

import io.vlinx.webview.callback.AsyncCallbackAction;
import io.vlinx.webview.net.NetError;
import io.vlinx.webview.net.tls.Certificate;
import java.util.function.Consumer;

/**
 * Invoked when an SSL/TLS certificate verification error occurs while loading an HTTPS URL.
 * Register with {@code browser.set(CertificateErrorCallback.class, ...)}; corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.browser.callback.CertificateErrorCallback}.
 *
 * <p>When no callback is registered, or if the callback throws an exception without responding, it
 * defaults to {@code deny()} and displays a certificate error page. If a legacy handler was installed
 * via {@code Network.setCertificateHandler}, that handler takes precedence and this callback is not
 * invoked.
 *
 * <p><b>Difference from JxBrowser:</b> CEF only invokes this callback for main-frame navigations;
 * certificate errors on subframes and subresources are blocked directly by Chromium without consulting
 * this callback.
 */
public interface CertificateErrorCallback extends BrowserAsyncCallback<CertificateErrorCallback.Params, CertificateErrorCallback.Action> {

    /** Parameters describing the certificate error. */
    interface Params {

        /** Network error code, e.g. {@link NetError#CERT_AUTHORITY_INVALID} for a self-signed certificate. */
        NetError error();

        /** URL that failed certificate verification. */
        String url();

        /** Returns {@code true} if the error occurred during a main-frame navigation. */
        boolean isMainFrame();

        /** Certificate presented by the server, including intermediate certificates. */
        Certificate certificate();
    }

    /** Callback response action; may only be invoked once. */
    final class Action extends AsyncCallbackAction<Integer> {

        /** Response code: reject the certificate and display an error page. */
        static final int DENY = 0;
        /** Response code: ignore the error and continue loading. */
        static final int ALLOW = 1;
        /** Response code: cancel the navigation without displaying an error page. */
        static final int CANCEL = 2;

        public Action(Consumer<Integer> consumer) {
            super(consumer);
        }

        /** Ignores this certificate error and continues loading. */
        public void allow() {
            respond(ALLOW);
        }

        /** Rejects the certificate and displays a certificate error page. */
        public void deny() {
            respond(DENY);
        }

        /** Cancels the navigation, keeping the current page without displaying an error page. */
        public void cancel() {
            respond(CANCEL);
        }
    }
}
