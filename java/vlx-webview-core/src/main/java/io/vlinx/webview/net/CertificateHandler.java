package io.vlinx.webview.net;

/**
 * Decides how to handle a TLS certificate verification error. Return {@code true} to proceed or
 * {@code false} to reject the connection.
 *
 * <p>Corresponds to JxBrowser's {@code VerifyCertificateCallback}.
 *
 * <p><b>When no handler is installed, certificate errors are rejected by default</b> and the
 * browser displays a certificate error page, preserving standard HTTPS security guarantees.
 *
 * <p>Runs on the instance's event thread.
 */
@FunctionalInterface
public interface CertificateHandler {

    boolean allow(CertificateError error);
}
