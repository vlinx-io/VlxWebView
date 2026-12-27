package io.vlinx.webview.net.tls;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.CertificateEncodingException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Client TLS certificate pairing a certificate with its private key.
 * Corresponds to {@code com.teamdev.jxbrowser.net.tls.ClientCertificate} in JxBrowser.
 *
 * <p><b>Difference from JxBrowser:</b> CEF can only select from the candidate client certificates
 * enumerated by Chromium during a server certificate request and cannot inject an arbitrary certificate
 * with an external private key. Consequently, passing a {@code ClientCertificate} constructed here to
 * {@code SelectClientCertificateCallback.Action.select(ClientCertificate)} takes effect only if it
 * matches one of the candidate certificates in the callback list.
 */
public interface ClientCertificate extends Certificate {

    /** Creates a client certificate with a private key and no intermediate certificates. */
    static ClientCertificate of(X509Certificate certificate, SslPrivateKey privateKey)
            throws CertificateEncodingException {
        return of(certificate, privateKey, List.of());
    }

    /**
     * Creates a client certificate with a private key and intermediate certificates.
     *
     * @throws NullPointerException if any argument is {@code null}
     * @throws CertificateEncodingException if a certificate cannot be encoded to DER
     */
    static ClientCertificate of(X509Certificate certificate, SslPrivateKey privateKey,
                                List<X509Certificate> intermediateCertificates)
            throws CertificateEncodingException {
        Objects.requireNonNull(certificate, "certificate");
        Objects.requireNonNull(privateKey, "privateKey");
        Objects.requireNonNull(intermediateCertificates, "intermediateCertificates");
        return new TlsClientCertificate(Certificate.of(certificate, intermediateCertificates), privateKey);
    }

    /**
     * Loads a client certificate from a key store file using the private key and certificate chain
     * of the first alias entry (excluding self-signed root certificates from intermediate certificates).
     *
     * @throws NullPointerException if any argument is {@code null}
     * @throws LoadClientCertificateException if the file cannot be read, the password is invalid, or the first entry has no certificates
     */
    static ClientCertificate of(Path keyStoreFile, String password, KeyStoreType keyStoreType) {
        Objects.requireNonNull(keyStoreFile, "keyStoreFile");
        Objects.requireNonNull(password, "password");
        Objects.requireNonNull(keyStoreType, "keyStoreType");
        try (InputStream in = Files.newInputStream(keyStoreFile)) {
            KeyStore store = KeyStore.getInstance(keyStoreType.name());
            store.load(in, password.toCharArray());
            String alias = Collections.list(store.aliases()).get(0);
            SslPrivateKey key = SslPrivateKey.of(store.getKey(alias, password.toCharArray()).getEncoded());
            java.security.cert.Certificate[] chain = store.getCertificateChain(alias);
            if (chain == null || chain.length == 0) {
                throw new LoadClientCertificateException(String.format("No certificates found in %s", keyStoreFile));
            }
            List<X509Certificate> intermediates = new ArrayList<>();
            for (int i = 1; i < chain.length; i++) {
                X509Certificate link = (X509Certificate) chain[i];
                if (!link.getSubjectX500Principal().getName().equals(link.getIssuerX500Principal().getName())) {
                    intermediates.add(link);
                }
            }
            return of((X509Certificate) chain[0], key, intermediates);
        } catch (GeneralSecurityException | IOException e) {
            throw new LoadClientCertificateException(String.format("Failed to load %s", keyStoreFile), e);
        }
    }

    /** Returns a defensive copy of the DER-encoded certificate bytes. */
    @Override
    byte[] derEncodedValue();

    /** Intermediate certificates for this client certificate. */
    @Override
    List<Certificate> intermediateCertificates();

    /** Private key associated with this client certificate. */
    SslPrivateKey privateKey();
}
