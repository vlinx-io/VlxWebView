package io.vlinx.webview.net.tls;

/** Key store format, whose enum names match the type strings accepted by {@link java.security.KeyStore#getInstance(String)}. */
public enum KeyStoreType {
    JCEKS,
    JKS,
    PKCS12
}
