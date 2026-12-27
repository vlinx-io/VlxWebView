package io.vlinx.webview.password;

import java.util.Objects;

/**
 * A saved login entry consisting of a URL and a login name.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.password.PasswordRecord}.
 *
 * <p><b>Plaintext passwords cannot be read back.</b> Use {@link #newBuilder(String, String)} to create
 * a record carrying a password for {@link PasswordStore#add(PasswordRecord)}; records retrieved from the engine
 * contain only the URL and login name. The password is excluded from {@code toString} and {@code equals}.
 *
 * <p>When {@link #blocked()} is {@code true}, the record marks a "never save passwords for this site" rule
 * rather than an actual credential.
 */
public final class PasswordRecord {

    private final String url;
    private final String login;
    private final boolean blocked;
    private final String password;

    public PasswordRecord(String url, String login, boolean blocked) {
        this(url, login, blocked, "");
    }

    private PasswordRecord(String url, String login, boolean blocked, String password) {
        this.url = Objects.requireNonNull(url, "url");
        this.login = login == null ? "" : login;
        this.blocked = blocked;
        this.password = password;
    }

    /**
     * Creates a builder for a login record to be stored.
     * Corresponds to JxBrowser's {@code PasswordRecord.newBuilder(url, password)}.
     *
     * @throws NullPointerException if either argument is {@code null}
     */
    public static Builder newBuilder(String url, String password) {
        return new Builder(url, password);
    }

    /** Creates an ordinary login record without a password (used for removal or comparison). */
    public static PasswordRecord of(String url, String login) {
        return new PasswordRecord(url, login, false);
    }

    /** Creates a "never save for this site" record. */
    public static PasswordRecord neverSaved(String url) {
        return new PasswordRecord(url, "", true);
    }

    /** Returns the site URL. */
    public String url() {
        return url;
    }

    /** Returns the login name, or an empty string if none is set. */
    public String login() {
        return login;
    }

    public boolean blocked() {
        return blocked;
    }

    /**
     * Returns the password supplied at construction time, or an empty string for records read from the engine.
     * <b>Internal use only.</b>
     */
    String password() {
        return password;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof PasswordRecord that && url.equals(that.url) && login.equals(that.login) && blocked == that.blocked;
    }

    @Override
    public int hashCode() {
        return Objects.hash(url, login, blocked);
    }

    @Override
    public String toString() {
        return "PasswordRecord[url=" + url + ", login=" + login + ", blocked=" + blocked + "]";
    }

    /** Builder for {@link PasswordRecord}. */
    public static final class Builder {
        private final String url;
        private final String password;
        private String login = "";

        private Builder(String url, String password) {
            this.url = Objects.requireNonNull(url, "url");
            this.password = Objects.requireNonNull(password, "password");
        }

        /**
         * Sets the login name.
         *
         * @throws NullPointerException if {@code value} is {@code null}
         */
        public Builder login(String value) {
            this.login = Objects.requireNonNull(value, "login");
            return this;
        }

        public PasswordRecord build() {
            return new PasswordRecord(url, login, false, password);
        }
    }
}
