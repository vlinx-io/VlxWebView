package io.vlinx.webview.browser.callback;

import io.vlinx.webview.callback.AsyncCallbackAction;
import io.vlinx.webview.net.HostPort;
import io.vlinx.webview.net.tls.Certificate;
import io.vlinx.webview.net.tls.ClientCertificate;
import java.util.List;
import java.util.function.Consumer;

/**
 * Invoked when a server requests a TLS client certificate for mutual authentication. Register with
 * {@code browser.set(SelectClientCertificateCallback.class, ...)}; corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.browser.callback.SelectClientCertificateCallback}.
 *
 * <p>The four text fields in {@link Params} provide Chromium's English certificate selection dialog
 * strings. If the callback throws an exception without responding, it defaults to {@code cancel()}. If
 * a legacy handler was installed via {@code Network.setClientCertificateHandler}, that handler takes
 * precedence and this callback is not invoked.
 *
 * <p><b>Difference from JxBrowser:</b> when no matching client certificates are available on the local
 * machine, CEF proceeds without a certificate rather than invoking this callback; {@code cancel()}
 * likewise continues without presenting a certificate (whether the server rejects the handshake is up
 * to the server); and {@code select(ClientCertificate)} only accepts certificates present in
 * {@link Params#certificates()}.
 */
public interface SelectClientCertificateCallback
        extends BrowserAsyncCallback<SelectClientCertificateCallback.Params, SelectClientCertificateCallback.Action> {

    /** Parameters of the client certificate selection request. */
    interface Params {

        /** Dialog title ({@code "Select a certificate"}). */
        String title();

        /** Dialog message, e.g. {@code "Select a certificate to authenticate yourself to example.com:443"}. */
        String message();

        /** Label for the "Select" button. */
        String selectActionText();

        /** Label for the "Cancel" button. */
        String cancelActionText();

        /** Returns {@code true} if the certificate was requested by an HTTPS proxy rather than an origin server. */
        boolean isProxy();

        /** Host and port of the server requesting the client certificate. */
        HostPort hostPort();

        /** Unmodifiable list of local client certificates issued by authorities accepted by the server; may be empty. */
        List<Certificate> certificates();
    }

    /** Callback response action; may only be invoked once. Responds with a certificate index, or {@code -1} to continue without a certificate. */
    final class Action extends AsyncCallbackAction<Object> {

        public Action(Consumer<Object> consumer) {
            super(consumer);
        }

        /**
         * Selects the certificate at the given index in {@link Params#certificates()}.
         *
         * @throws IllegalArgumentException if {@code index} is negative
         */
        public void select(int index) {
            if (index < 0) {
                throw new IllegalArgumentException("index must not be negative: " + index);
            }
            respond(index);
        }

        /**
         * Selects the given client certificate.
         *
         * @throws NullPointerException if {@code certificate} is {@code null}
         */
        public void select(ClientCertificate certificate) {
            respond(java.util.Objects.requireNonNull(certificate, "certificate"));
        }

        /** Proceeds without selecting a client certificate. */
        public void cancel() {
            respond(-1);
        }
    }
}
