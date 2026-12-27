package io.vlinx.webview.net.tls;

import java.util.List;

/** <b>Internal use only:</b> constructs {@link Certificate} objects from raw DER bytes received from the host. */
public final class Certificates {

    /** Builds a certificate from leaf and intermediate DER bytes; empty leaf bytes produce an empty certificate ({@code toX509Certificate()} returns empty). */
    public static Certificate fromDer(byte[] der, List<byte[]> intermediates) {
        return TlsCertificate.fromDer(der, intermediates);
    }

    private Certificates() {
    }
}
