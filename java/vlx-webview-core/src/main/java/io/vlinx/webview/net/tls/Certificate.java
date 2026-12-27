package io.vlinx.webview.net.tls;

import java.io.ByteArrayInputStream;
import java.security.cert.CertificateEncodingException;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * An X.509 certificate consisting of its raw DER-encoded bytes and any intermediate certificates
 * supplied by the server. Corresponds to {@code com.teamdev.jxbrowser.net.tls.Certificate} in JxBrowser.
 * Value object: two instances with identical content compare equal.
 */
public interface Certificate {

    /** Creates an instance from a JDK {@link X509Certificate} without intermediate certificates. */
    static Certificate of(X509Certificate certificate) throws CertificateEncodingException {
        return of(certificate, List.of());
    }

    /**
     * Creates an instance from a JDK {@link X509Certificate} and intermediate certificates.
     *
     * @throws NullPointerException if any argument is {@code null}
     * @throws CertificateEncodingException if a certificate cannot be encoded to DER
     */
    static Certificate of(X509Certificate certificate, List<X509Certificate> intermediateCertificates)
            throws CertificateEncodingException {
        Objects.requireNonNull(certificate, "certificate");
        Objects.requireNonNull(intermediateCertificates, "intermediateCertificates");
        List<Certificate> chain = new ArrayList<>();
        for (X509Certificate intermediate : intermediateCertificates) {
            chain.add(of(intermediate));
        }
        return new TlsCertificate(certificate.getEncoded(), chain);
    }

    /** Returns a defensive copy of the DER-encoded certificate bytes. */
    byte[] derEncodedValue();

    /** Unmodifiable list of intermediate certificates starting from the immediate issuer, or empty if none. */
    List<Certificate> intermediateCertificates();

    /** Converts this certificate to a JDK {@link X509Certificate}, or empty if the DER bytes are empty or unparseable. */
    default Optional<X509Certificate> toX509Certificate() {
        try {
            return Optional.of(X509Certificates.of(new ByteArrayInputStream(derEncodedValue())));
        } catch (CertificateException e) {
            return Optional.empty();
        }
    }
}
