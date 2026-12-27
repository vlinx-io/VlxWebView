package io.vlinx.webview.net.tls;

/** Thrown when loading a client certificate from a key store file fails (for example, unreadable file, invalid password, or missing certificate). */
public final class LoadClientCertificateException extends RuntimeException {

    LoadClientCertificateException(String message) {
        super(message);
    }

    LoadClientCertificateException(String message, Throwable cause) {
        super(message, cause);
    }
}
