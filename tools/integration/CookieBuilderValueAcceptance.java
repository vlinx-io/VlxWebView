package io.vlinx.webview.integration;

import io.vlinx.webview.net.Cookie;
import io.vlinx.webview.time.Timestamp;
import java.time.Instant;
import java.util.Arrays;

/** Pure Cookie value model only; no storage wire, page, profile or OS configuration. */
public final class CookieBuilderValueAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean throwsType(Class<? extends RuntimeException> type, Runnable action) {
        try { action.run(); return false; }
        catch (RuntimeException e) { return type.isInstance(e); }
    }

    public static void main(String[] args) {
        // newBuilder: empty/blank domain is IllegalArgumentException; null is not mapped to IAE.
        for (String blank : new String[] {"", " ", "\t\n"}) {
            check("domain rejects blank length " + blank.length(),
                    throwsType(IllegalArgumentException.class, () -> Cookie.newBuilder(blank)));
        }
        check("null domain NPE", throwsType(NullPointerException.class, () -> Cookie.newBuilder(null)));

        // Defaults.
        long before = System.currentTimeMillis();
        Cookie.Builder builder = Cookie.newBuilder("example.test");
        long after = System.currentTimeMillis();
        Cookie defaults = builder.build();
        check("domain preserved", defaults.domain().equals("example.test"));
        check("unspecified name empty", defaults.name().isEmpty());
        check("unspecified value empty", defaults.value().isEmpty());
        check("unspecified secure false", !defaults.isSecure());
        check("unspecified httpOnly false", !defaults.isHttpOnly());
        check("session expiration NONE", defaults.expirationTime().toMicros() == Timestamp.NONE.toMicros());
        check("session cookie", defaults.sessionOnly());
        check("default creation inside builder clock bracket",
                defaults.creationTime().toMillis() >= before && defaults.creationTime().toMillis() <= after);
        check("default SameSite LAX_MODE", defaults.sameSite() == Cookie.SameSite.LAX_MODE);

        // Every setter returns the same builder.
        check("name setter same builder", builder.name("__Host-owned") == builder);
        check("value setter same builder", builder.value("value") == builder);
        check("path setter same builder", builder.path("/") == builder);
        check("secure setter same builder", builder.secure(true) == builder);
        check("httpOnly setter same builder", builder.httpOnly(true) == builder);
        Timestamp creation = Timestamp.NONE;
        Timestamp expiration = Timestamp.fromMicros(1_234_567);
        check("creation setter same builder", builder.creationTime(creation) == builder);
        check("expiration setter same builder", builder.expirationTime(expiration) == builder);
        check("sameSite setter same builder", builder.sameSite(Cookie.SameSite.NONE) == builder);

        // Explicit values preserved.
        Cookie first = builder.build();
        check("__Host prefix keeps given domain", first.domain().equals("example.test"));
        check("explicit name", first.name().equals("__Host-owned"));
        check("explicit value", first.value().equals("value"));
        check("explicit path", first.path().equals("/"));
        check("explicit secure", first.isSecure() && first.secure());
        check("explicit httpOnly", first.isHttpOnly() && first.httpOnly());
        check("creation epoch value preserved", first.creationTime().toMicros() == 0);
        check("expiration microseconds preserved", first.expirationTime().toMicros() == 1_234_567);
        check("expiration makes persistent cookie", !first.sessionOnly());
        check("explicit SameSite NONE", first.sameSite() == Cookie.SameSite.NONE);
        Timestamp later = Timestamp.fromInstant(Instant.parse("2031-02-03T04:05:06.123456Z"));
        check("future expiration microseconds preserved",
                builder.expirationTime(later).build().expirationTime().toMicros() == later.toMicros());
        check("explicit NONE expiration is session",
                builder.expirationTime(Timestamp.NONE).build().expirationTime().toMicros() == 0
                        && builder.build().sessionOnly());
        builder.expirationTime(expiration);

        // build() is a snapshot; later builder changes do not leak.
        builder.value("next").secure(false).creationTime(Timestamp.fromMicros(2)).sameSite(Cookie.SameSite.STRICT_MODE);
        Cookie next = builder.build();
        check("prior build snapshot", first.value().equals("value") && first.isSecure()
                && first.creationTime().toMicros() == 0 && first.sameSite() == Cookie.SameSite.NONE);
        check("next build current fields", next.value().equals("next") && !next.isSecure()
                && next.creationTime().toMicros() == 2 && next.sameSite() == Cookie.SameSite.STRICT_MODE);
        check("independent builder", Cookie.newBuilder("other.test").build().name().isEmpty());

        // Null setter arguments are rejected rather than silently stored.
        for (Runnable nullSet : new Runnable[] {
                () -> builder.name(null), () -> builder.value(null), () -> builder.path(null),
                () -> builder.creationTime(null), () -> builder.expirationTime(null),
                () -> builder.sameSite(null)}) {
            check("null setter argument NPE " + checks, throwsType(NullPointerException.class, nullSet));
        }

        // SameSite constants and order match the 9.5.0 enum.
        check("SameSite values order", Arrays.toString(Cookie.SameSite.values())
                .equals("[STRICT_MODE, LAX_MODE, NONE]"));
        check("SameSite valueOf", Cookie.SameSite.valueOf("LAX_MODE") == Cookie.SameSite.LAX_MODE);
        check("CEF unspecified reads as LAX_MODE", Cookie.SameSite.fromCode(0) == Cookie.SameSite.LAX_MODE);
        check("CEF codes round trip", Arrays.stream(Cookie.SameSite.values())
                .allMatch(value -> Cookie.SameSite.fromCode(value.code()) == value));

        // Getters on cookies read back from storage (record constructor path).
        Instant created = Instant.parse("2026-10-17T01:02:03.456789Z");
        Cookie stored = new Cookie("n", "v", ".example.test", "/p", true, false, created, null, null,
                Cookie.SameSite.STRICT_MODE, Cookie.Priority.MEDIUM);
        check("stored creation microseconds", stored.creationTime().toInstant().equals(created));
        check("stored session expiration NONE", stored.expirationTime().toMicros() == 0);
        check("stored boolean getters", stored.isSecure() && !stored.isHttpOnly());
        check("legacy of() defaults to LAX_MODE",
                Cookie.of("a", "b", "example.test", "/").sameSite() == Cookie.SameSite.LAX_MODE);

        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
