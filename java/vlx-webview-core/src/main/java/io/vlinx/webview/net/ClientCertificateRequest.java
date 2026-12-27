package io.vlinx.webview.net;

import java.util.List;

/**
 * A server or proxy request for a TLS client certificate.
 *
 * <p>Corresponds to JxBrowser's {@code SelectClientCertificateCallback.Params}.
 *
 * @param proxy        {@code true} if the client certificate is requested by an HTTPS proxy rather
 *                     than the origin server
 * @param host         the requesting host name
 * @param port         the requesting port
 * @param certificates candidate client certificates. <b>This list has already been filtered by
 *                     Chromium</b> to include only certificates issued by CAs trusted by the server;
 *                     an empty list is common when no matching client certificate is installed locally
 */
public record ClientCertificateRequest(boolean proxy,
                                       String host,
                                       int port,
                                       List<Certificate> certificates) {

    /** Default dialog title for certificate selection UIs (CEF does not provide localized strings). */
    public String title() {
        return "Select Certificate";
    }

    public String message() {
        return (proxy ? "Proxy server " : "Site ") + host + ":" + port + " requires a client certificate.";
    }

    public String selectActionText() {
        return "Select";
    }

    public String cancelActionText() {
        return "Cancel";
    }
}
