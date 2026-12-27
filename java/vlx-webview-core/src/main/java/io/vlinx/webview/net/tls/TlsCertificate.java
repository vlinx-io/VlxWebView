package io.vlinx.webview.net.tls;

import java.util.Arrays;
import java.util.List;

/** Default implementation of {@link Certificate}. */
final class TlsCertificate implements Certificate {

    private final byte[] der;
    private final List<Certificate> intermediates;

    TlsCertificate(byte[] der, List<Certificate> intermediates) {
        this.der = der == null ? new byte[0] : der.clone();
        this.intermediates = intermediates == null ? List.of() : List.copyOf(intermediates);
    }

    /** Internal use: creates an instance from raw DER bytes sent by the host (accepts empty DER payloads). */
    static Certificate fromDer(byte[] der, List<byte[]> intermediates) {
        return new TlsCertificate(der, intermediates.stream()
                .<Certificate>map(bytes -> new TlsCertificate(bytes, List.of())).toList());
    }

    @Override
    public byte[] derEncodedValue() {
        return der.clone();
    }

    @Override
    public List<Certificate> intermediateCertificates() {
        return intermediates;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof TlsCertificate that && Arrays.equals(der, that.der)
                && intermediates.equals(that.intermediates);
    }

    @Override
    public int hashCode() {
        return 31 * Arrays.hashCode(der) + intermediates.hashCode();
    }

    @Override
    public String toString() {
        return "Certificate[" + der.length + " bytes, " + intermediates.size() + " intermediate]";
    }
}
