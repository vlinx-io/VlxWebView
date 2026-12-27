package io.vlinx.webview;

/**
 * Keyring backend used on Linux to store password and cookie encryption keys, corresponding to
 * Chromium's {@code --password-store} command-line switch. Ignored on macOS and Windows, which
 * always use the operating system keychain.
 *
 * <p>When left unset on Linux, the host defaults to {@link #BASIC} so system keyrings are not queried.
 */
public enum PasswordStore {
    AUTO("auto"),
    KWALLET("kwallet"),
    KWALLET5("kwallet5"),
    GNOME("gnome"),
    GNOME_KEYRING("gnome-keyring"),
    GNOME_LIBSECRET("gnome-libsecret"),
    BASIC("basic");

    private final String value;

    PasswordStore(String value) {
        this.value = value;
    }

    /** Policy name matching JxBrowser's {@code PasswordStore.value()} ({@code "auto"} for automatic detection). */
    public String value() {
        return value;
    }

    /** Value passed to Chromium's {@code --password-store} switch ({@code "detect"} for {@link #AUTO}, otherwise {@link #value()}). */
    String switchValue() {
        return this == AUTO ? "detect" : value;
    }
}
