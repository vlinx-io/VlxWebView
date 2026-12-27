package io.vlinx.webview.net.tls;

import java.util.Arrays;
import java.util.Objects;

/**
 * A DER-encoded (PKCS#8) private key of a client certificate.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.net.tls.SslPrivateKey}.
 */
public interface SslPrivateKey {

    /**
     * Wraps a DER-encoded private key, copying the provided byte array.
     *
     * @throws NullPointerException     if {@code derEncodedValue} is {@code null}
     * @throws IllegalArgumentException if {@code derEncodedValue} is empty
     */
    static SslPrivateKey of(byte[] derEncodedValue) {
        Objects.requireNonNull(derEncodedValue, "derEncodedValue");
        if (derEncodedValue.length == 0) {
            throw new IllegalArgumentException(
                    "The DER-encoded representation of the SSL private key cannot be empty.");
        }
        byte[] copy = derEncodedValue.clone();
        return new SslPrivateKey() {
            @Override
            public byte[] derEncodedValue() {
                return copy.clone();
            }

            @Override
            public boolean equals(Object other) {
                return other instanceof SslPrivateKey key && Arrays.equals(copy, key.derEncodedValue());
            }

            @Override
            public int hashCode() {
                return Arrays.hashCode(copy);
            }

            @Override
            public String toString() {
                return "SslPrivateKey[" + copy.length + " bytes]";
            }
        };
    }

    /** Returns a defensive copy of the DER-encoded private key bytes. */
    byte[] derEncodedValue();
}
