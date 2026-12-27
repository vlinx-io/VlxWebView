package io.vlinx.webview.net.tls;

import java.io.InputStream;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;

/**
 * Utility for reading X.509 certificates in either PEM or DER format.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.net.tls.X509Certificates}.
 */
public final class X509Certificates {

    /**
     * Reads an X.509 certificate from the given input stream without closing the stream.
     *
     * @throws CertificateException if the stream content is not a valid X.509 certificate
     */
    public static X509Certificate of(InputStream stream) throws CertificateException {
        return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(stream);
    }

    private X509Certificates() {
    }
}
