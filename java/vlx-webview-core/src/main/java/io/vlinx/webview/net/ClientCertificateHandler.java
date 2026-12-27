package io.vlinx.webview.net;

/**
 * Selects a client certificate when requested by a server during a TLS handshake.
 *
 * <p>Return the zero-based index of the chosen certificate in
 * {@link ClientCertificateRequest#certificates()}, or {@code -1} to continue without presenting a
 * client certificate (which normally causes the server to reject the connection).
 *
 * <p>When no handler is installed, CEF's default behavior applies: if the candidate list is empty,
 * the connection proceeds without a certificate; otherwise, the system certificate selection dialog
 * is shown.
 *
 * <p>Runs on the instance's event thread.
 */
@FunctionalInterface
public interface ClientCertificateHandler {

    int select(ClientCertificateRequest request);
}
