package io.vlinx.webview.net;

import io.vlinx.webview.time.Timestamp;
import java.time.Instant;
import java.util.Objects;

/**
 * An HTTP cookie.
 *
 * <p>Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.net.Cookie}.
 *
 * @param name       the cookie name
 * @param value      the cookie value
 * @param domain     the effective domain; a leading dot (e.g., {@code .example.com}) includes subdomains
 * @param path       the effective path prefix
 * @param secure     whether the cookie is sent only over HTTPS/WSS
 * @param httpOnly   whether the cookie is inaccessible to page JavaScript
 * @param creation   creation timestamp; ignored when setting a cookie (populated by the browser)
 * @param lastAccess last access timestamp; ignored when setting a cookie (populated by the browser)
 * @param expires    expiration timestamp, or {@code null} for a session cookie discarded when the browser closes
 * @param sameSite   cross-site request policy
 * @param priority   eviction priority when cookie storage is full
 */
public record Cookie(String name,
                     String value,
                     String domain,
                     String path,
                     boolean secure,
                     boolean httpOnly,
                     Instant creation,
                     Instant lastAccess,
                     Instant expires,
                     SameSite sameSite,
                     Priority priority) {

    /**
     * Controls whether this cookie is sent with cross-site requests.
     *
     * <p>Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.cookie.SameSite}, with matching
     * constant names and declaration order. Numeric codes match CEF's {@code cef_cookie_same_site_t}.
     */
    public enum SameSite {
        /** Never sent with cross-site requests. */
        STRICT_MODE(3),
        /** Sent with cross-site top-level navigations; modern browser default and {@link Builder} default. */
        LAX_MODE(2),
        /** Sent with all cross-site requests; requires {@code secure} to be enabled or the browser will reject it. */
        NONE(1);

        private final int code;

        SameSite(int code) {
            this.code = code;
        }

        public int code() {
            return code;
        }

        /** Maps CEF's "unspecified" ({@code 0}) and unknown codes to {@link #LAX_MODE} per Chromium defaults. */
        public static SameSite fromCode(int code) {
            for (SameSite value : values()) {
                if (value.code == code) {
                    return value;
                }
            }
            return LAX_MODE;
        }
    }

    /** Eviction priority when cookie storage limits are reached. Numeric codes match CEF's {@code cef_cookie_priority_t}. */
    public enum Priority {
        LOW(-1),
        MEDIUM(0),
        HIGH(1);

        private final int code;

        Priority(int code) {
            this.code = code;
        }

        public int code() {
            return code;
        }

        public static Priority fromCode(int code) {
            for (Priority value : values()) {
                if (value.code == code) {
                    return value;
                }
            }
            return MEDIUM;
        }
    }

    /**
     * Creates a session cookie with the given name, value, domain, and path, using default attributes.
     *
     * <p>Has no expiration timestamp (session-only). For a persistent cookie, use {@link #expiring}.
     */
    public static Cookie of(String name, String value, String domain, String path) {
        return new Cookie(name, value, domain, path, false, false, null, null, null,
                SameSite.LAX_MODE, Priority.MEDIUM);
    }

    /** Creates a persistent cookie with the given name, value, domain, path, and expiration time. */
    public static Cookie expiring(String name, String value, String domain, String path,
                                  Instant expires) {
        return new Cookie(name, value, domain, path, false, false, null, null, expires,
                SameSite.LAX_MODE, Priority.MEDIUM);
    }

    /** Returns {@code true} if this is a session cookie discarded when the browser closes. */
    public boolean sessionOnly() {
        return expires == null;
    }

    /**
     * Creates a {@link Builder} initialized with the cookie's effective domain, matching JxBrowser's builder style.
     *
     * @param domain the effective domain (still required even for cookies with the {@code __Host-} prefix)
     * @throws IllegalArgumentException if {@code domain} is empty or blank
     */
    public static Builder newBuilder(String domain) {
        Objects.requireNonNull(domain, "domain");
        if (domain.isBlank()) {
            throw new IllegalArgumentException("Cookie domain must not be empty or blank");
        }
        return new Builder(domain);
    }

    /** Returns {@code true} if this cookie is sent only over HTTPS/WSS. Alias of {@link #secure()} matching JxBrowser. */
    public boolean isSecure() {
        return secure;
    }

    /** Returns {@code true} if this cookie is inaccessible to page JavaScript. Alias of {@link #httpOnly()} matching JxBrowser. */
    public boolean isHttpOnly() {
        return httpOnly;
    }

    /** Creation time at microsecond precision, or {@link Timestamp#NONE} if unspecified. */
    public Timestamp creationTime() {
        return creation == null ? Timestamp.NONE : Timestamp.fromInstant(creation);
    }

    /** Expiration time at microsecond precision, or {@link Timestamp#NONE} for a session cookie. */
    public Timestamp expirationTime() {
        return expires == null ? Timestamp.NONE : Timestamp.fromInstant(expires);
    }

    /**
     * Builder for {@link Cookie}, obtained via {@link #newBuilder(String)}.
     *
     * <p>Each setter mutates and returns this builder; {@link #build()} creates a new immutable
     * {@link Cookie} snapshot unaffected by subsequent builder changes. Not thread-safe.
     */
    public static final class Builder {
        private final String domain;
        private String name = "";
        private String value = "";
        private String path = "";
        private boolean secure;
        private boolean httpOnly;
        private Timestamp creationTime;
        private Timestamp expirationTime;
        private SameSite sameSite = SameSite.LAX_MODE;

        private Builder(String domain) {
            this.domain = domain;
            this.creationTime = Timestamp.fromMillis(System.currentTimeMillis());
        }

        public Builder name(String name) {
            this.name = Objects.requireNonNull(name, "name");
            return this;
        }

        public Builder value(String value) {
            this.value = Objects.requireNonNull(value, "value");
            return this;
        }

        /** Sets the effective path prefix, such as {@code "/"}. */
        public Builder path(String path) {
            this.path = Objects.requireNonNull(path, "path");
            return this;
        }

        public Builder secure(boolean secure) {
            this.secure = secure;
            return this;
        }

        public Builder httpOnly(boolean httpOnly) {
            this.httpOnly = httpOnly;
            return this;
        }

        /** Defaults to the time when this builder was created if not explicitly set. */
        public Builder creationTime(Timestamp creationTime) {
            this.creationTime = Objects.requireNonNull(creationTime, "creationTime");
            return this;
        }

        /** Produces a session cookie if unset or set to {@link Timestamp#NONE}. */
        public Builder expirationTime(Timestamp expirationTime) {
            this.expirationTime = Objects.requireNonNull(expirationTime, "expirationTime");
            return this;
        }

        /** Defaults to {@link SameSite#LAX_MODE} if unset. {@link SameSite#NONE} also requires {@code secure(true)}. */
        public Builder sameSite(SameSite sameSite) {
            this.sameSite = Objects.requireNonNull(sameSite, "sameSite");
            return this;
        }

        public Cookie build() {
            Instant expires = expirationTime == null || expirationTime.toMicros() == 0
                    ? null : expirationTime.toInstant();
            return new Cookie(name, value, domain, path, secure, httpOnly,
                    creationTime.toInstant(), null, expires, sameSite, Priority.MEDIUM);
        }
    }
}
