package io.vlinx.webview.net.tls;

import java.util.List;

/** Default implementation of {@link ClientCertificate}. */
final class TlsClientCertificate implements ClientCertificate {

    private final Certificate certificate;
    private final SslPrivateKey privateKey;

    TlsClientCertificate(Certificate certificate, SslPrivateKey privateKey) {
        this.certificate = certificate;
        this.privateKey = privateKey;
    }

    @Override
    public byte[] derEncodedValue() {
        return certificate.derEncodedValue();
    }

    @Override
    public List<Certificate> intermediateCertificates() {
        return certificate.intermediateCertificates();
    }

    @Override
    public SslPrivateKey privateKey() {
        return privateKey;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof TlsClientCertificate that && certificate.equals(that.certificate)
                && privateKey.equals(that.privateKey);
    }

    @Override
    public int hashCode() {
        return 31 * certificate.hashCode() + privateKey.hashCode();
    }

    @Override
    public String toString() {
        return "ClientCertificate[" + certificate + "]";
    }
}
