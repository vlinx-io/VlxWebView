package io.vlinx.webview.net;

import java.io.ByteArrayInputStream;
import java.security.cert.CertificateEncodingException;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Directly accessible fields of an X.509 certificate. For full certificate details, call
 * {@link #toX509Certificate()} to obtain a standard JDK {@link X509Certificate}, or parse
 * {@link #der()} directly.
 *
 * @param subjectName              the subject distinguished name
 * @param commonName               the subject Common Name (CN), typically the domain name
 * @param issuerName               the issuer distinguished name; equal to {@code subjectName} for
 *                                 self-signed certificates
 * @param validFrom                the start of the certificate validity period
 * @param validUntil               the end of the certificate validity period
 * @param der                      the raw DER-encoded certificate bytes
 * @param intermediateCertificates intermediate certificates supplied by the server, ordered from
 *                                 the immediate issuer up to the certificate below the root CA, or
 *                                 an empty list if none were supplied
 */
public record Certificate(String subjectName,
                          String commonName,
                          String issuerName,
                          Instant validFrom,
                          Instant validUntil,
                          byte[] der,
                          List<Certificate> intermediateCertificates) {

    public Certificate {
        intermediateCertificates = intermediateCertificates == null
                ? List.of() : List.copyOf(intermediateCertificates);
    }

    public Certificate(String subjectName, String commonName, String issuerName,
                       Instant validFrom, Instant validUntil, byte[] der) {
        this(subjectName, commonName, issuerName, validFrom, validUntil, der, List.of());
    }

    /**
     * Creates an instance from a standard JDK {@link X509Certificate}.
     *
     * @throws CertificateEncodingException if the certificate cannot be encoded as DER
     */
    public static Certificate of(X509Certificate certificate) throws CertificateEncodingException {
        return of(certificate, List.of());
    }

    /**
     * Creates an instance from a standard JDK {@link X509Certificate} and its intermediate chain.
     *
     * @throws CertificateEncodingException if a certificate cannot be encoded as DER
     */
    public static Certificate of(X509Certificate certificate,
                                 List<X509Certificate> intermediates)
            throws CertificateEncodingException {
        List<Certificate> chain = new ArrayList<>();
        for (X509Certificate intermediate : intermediates) {
            chain.add(of(intermediate, List.of()));
        }
        String subject = certificate.getSubjectX500Principal().getName();
        String issuer = certificate.getIssuerX500Principal().getName();
        return new Certificate(subject, commonNameOf(subject), issuer,
                certificate.getNotBefore().toInstant(), certificate.getNotAfter().toInstant(),
                certificate.getEncoded(), chain);
    }

    /** Decodes a certificate from raw DER bytes, returning {@code null} if empty or malformed. */
    static Certificate fromDer(byte[] der) {
        try {
            return of(parse(der), List.of());
        } catch (CertificateException e) {
            return null;
        }
    }

    /** Returns {@code true} if the certificate is self-signed (issuer equals subject). */
    public boolean selfSigned() {
        return !issuerName.isEmpty() && issuerName.equals(subjectName);
    }

    /** Converts this certificate to a standard JDK {@link X509Certificate}, or empty if DER is missing or invalid. */
    public Optional<X509Certificate> toX509Certificate() {
        if (der == null || der.length == 0) {
            return Optional.empty();
        }
        try {
            return Optional.of(parse(der));
        } catch (CertificateException e) {
            return Optional.empty();
        }
    }

    private static X509Certificate parse(byte[] der) throws CertificateException {
        CertificateFactory factory = CertificateFactory.getInstance("X.509");
        return (X509Certificate) factory.generateCertificate(new ByteArrayInputStream(der));
    }

    /** Extracts the {@code CN} attribute from an RFC 2253 distinguished name. */
    private static String commonNameOf(String distinguishedName) {
        for (String part : distinguishedName.split(",(?=(?:[^\"]*\"[^\"]*\")*[^\"]*$)")) {
            String trimmed = part.trim();
            if (trimmed.regionMatches(true, 0, "CN=", 0, 3)) {
                return trimmed.substring(3);
            }
        }
        return "";
    }
}
