package io.vlinx.webview.net;

/**
 * Details of a TLS certificate verification failure.
 *
 * <p>Corresponds to JxBrowser's {@code VerifyCertificateCallback.Params}.
 *
 * @param url         the URL whose certificate failed verification
 * @param errorCode   the CEF error code (e.g., {@code -200} for {@code ERR_CERT_COMMON_NAME_INVALID},
 *                    {@code -201} for expired certificate, {@code -202} for untrusted authority /
 *                    self-signed certificate)
 * @param certStatus  Chromium's certificate status bitmask (see {@code cef_cert_status_t})
 * @param certificate the certificate presented by the server, or {@code null} if unavailable
 * @param mainFrame   whether the failure occurred on a main-frame navigation
 */
public record CertificateError(String url,
                               int errorCode,
                               int certStatus,
                               Certificate certificate,
                               boolean mainFrame) {

    /**
     * Returns {@code true} if this error occurred during a main-frame navigation. Because CEF does
     * not report this flag directly, the host determines it by comparing the request URL against
     * the main frame's pending navigation URL.
     */
    public boolean isMainFrame() {
        return mainFrame;
    }
}
