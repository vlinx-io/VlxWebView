package io.vlinx.webview.net;

import java.io.InputStream;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;

/** Utility for reading X.509 certificates from PEM or DER streams. */
public final class X509Certificates {

    /**
     * Reads an X.509 certificate from the given input stream.
     *
     * @throws CertificateException if the stream does not contain a valid X.509 certificate
     */
    public static X509Certificate of(InputStream stream) throws CertificateException {
        CertificateFactory factory = CertificateFactory.getInstance("X.509");
        return (X509Certificate) factory.generateCertificate(stream);
    }

    private X509Certificates() {
    }
}
