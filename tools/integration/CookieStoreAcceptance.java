package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.net.Cookie;
import io.vlinx.webview.net.CookieStore;
import io.vlinx.webview.profile.Profile;
import io.vlinx.webview.profile.Profiles;
import java.nio.file.Files;
import java.nio.file.Path;
import io.vlinx.webview.time.TimeRange;
import io.vlinx.webview.time.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/** JxBrowser-shaped synchronous CookieStore methods against the real engine cookie store. */
public final class CookieStoreAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static String describe(List<Cookie> cookies) {
        return cookies.stream().map(c -> c.name() + "@" + c.domain() + c.path()).collect(Collectors.joining(", "));
    }

    private static boolean iae(Runnable action) {
        try { action.run(); return false; }
        catch (IllegalArgumentException expected) { return true; }
    }

    private static Cookie named(List<Cookie> cookies, String name, String path) {
        return cookies.stream().filter(c -> c.name().equals(name) && c.path().equals(path)).findFirst().orElse(null);
    }

    private static void run(CookieStore store) throws Exception {
        store.deleteAll();
        List<Cookie> empty = store.cookies();
        check("cookies() empty after deleteAll", empty.isEmpty());
        check("cookies() immutable", iae(() -> { }) || unsupported(() -> empty.add(null)));
        check("cookies(\"\") IAE", iae(() -> store.cookies("")));
        check("cookies(blank) IAE", iae(() -> store.cookies("  \t")));

        store.set(Cookie.newBuilder("vlx.test").name("same").value("root").path("/").build());
        store.set(Cookie.newBuilder("vlx.test").name("same").value("deep").path("/deep/er").build());
        Thread.sleep(20);
        store.set(Cookie.newBuilder("vlx.test").name("later").value("2").path("/").build());
        store.set(Cookie.newBuilder("vlx.test").name("hidden").value("h").path("/").httpOnly(true).build());
        Timestamp expires = Timestamp.fromInstant(Instant.now().plusSeconds(86400));
        store.set(Cookie.newBuilder("vlx.test").name("persistent").value("p").path("/")
                .expirationTime(expires).build());
        store.set(Cookie.newBuilder("vlx.test").name("__Host-only").value("h").path("/").secure(true).build());

        List<Cookie> all = store.cookies();
        System.out.println("OBSERVED cookies() = " + describe(all));
        check("all six cookies present", all.size() == 6);
        check("longest path first", all.get(0).path().equals("/deep/er"));
        boolean ordered = true;
        for (int i = 1; i < all.size(); i++) {
            Cookie a = all.get(i - 1), b = all.get(i);
            if (a.path().length() < b.path().length()) ordered = false;
            if (a.path().length() == b.path().length()
                    && a.creationTime().toMicros() > b.creationTime().toMicros()) ordered = false;
        }
        check("ordered by path length desc then creation asc", ordered);
        check("same before later on equal path (earlier creation)",
                all.indexOf(named(all, "same", "/")) < all.indexOf(named(all, "later", "/")));
        check("result immutable", unsupported(() -> all.clear()));
        check("httpOnly cookie included", named(all, "hidden", "/") != null && named(all, "hidden", "/").isHttpOnly());
        Cookie persistent = named(all, "persistent", "/");
        check("persistent expiration kept to the millisecond",
                persistent != null && Math.abs(persistent.expirationTime().toMillis() - expires.toMillis()) < 1000);
        Cookie host = named(all, "__Host-only", "/");
        check("__Host- cookie stored host-only and secure",
                host != null && host.domain().equals("vlx.test") && host.isSecure());
        check("domain cookie stored with leading dot", named(all, "later", "/").domain().equals(".vlx.test"));

        List<Cookie> forDeep = store.cookies("http://vlx.test/deep/er/page");
        System.out.println("OBSERVED cookies(deep) = " + describe(forDeep));
        check("cookies(url) includes both path matches", named(forDeep, "same", "/deep/er") != null
                && named(forDeep, "same", "/") != null);
        check("cookies(url) includes httpOnly", named(forDeep, "hidden", "/") != null);
        check("cookies(url) excludes secure cookie for http", named(forDeep, "__Host-only", "/") == null);
        check("cookies(url) ordered longest path first", forDeep.get(0).path().equals("/deep/er"));
        List<Cookie> forRoot = store.cookies("http://vlx.test/");
        check("cookies(root url) excludes deeper path", named(forRoot, "same", "/deep/er") == null
                && named(forRoot, "same", "/") != null);

        // delete(Cookie) removes exactly that cookie, not the same name on another path.
        store.delete(named(all, "same", "/deep/er"));
        List<Cookie> afterDelete = store.cookies();
        check("delete(read-back cookie) removed it", named(afterDelete, "same", "/deep/er") == null);
        check("delete kept same name on other path", named(afterDelete, "same", "/") != null);
        store.delete(Cookie.newBuilder("vlx.test").name("later").path("/").build());
        check("delete(built cookie, domain without dot) removed it", named(store.cookies(), "later", "/") == null);
        int before = store.cookies().size();
        store.delete(Cookie.newBuilder("vlx.test").name("nope").path("/").build());
        check("delete of missing cookie is a no-op", store.cookies().size() == before);

        // set(Cookie) rejection.
        check("set SameSite=NONE without secure IAE", iae(() -> store.set(Cookie.newBuilder("vlx.test")
                .name("bad").value("v").path("/").sameSite(Cookie.SameSite.NONE).build())));
        check("rejected cookie not stored", named(store.cookies(), "bad", "/") == null);

        // deleteAll(TimeRange) by creation time.
        Thread.sleep(50);
        Timestamp mark = Timestamp.fromInstant(Instant.now());
        Thread.sleep(50);
        store.set(Cookie.newBuilder("vlx.test").name("fresh1").value("1").path("/").build());
        store.set(Cookie.newBuilder("vlx.test").name("fresh2").value("2").path("/").build());
        int olderCount = store.cookies().size() - 2;
        int fresh = store.deleteAll(TimeRange.startingFrom(mark));
        check("deleteAll(range after mark) deleted only the two fresh cookies", fresh == 2);
        List<Cookie> remaining = store.cookies();
        check("older cookies untouched by range delete", remaining.size() == olderCount
                && named(remaining, "fresh1", "/") == null);
        int older = store.deleteAll(TimeRange.upTo(mark));
        check("deleteAll(range before mark) deleted the rest", older == olderCount);

        store.set(Cookie.newBuilder("vlx.test").name("keep").value("k").path("/")
                .expirationTime(expires).build());
        store.persist();
        check("persist() returns and cookie still readable", named(store.cookies(), "keep", "/") != null);
        int cleared = store.deleteAll();
        check("deleteAll() counts what it removed", cleared == 1);
        check("store empty at end", store.cookies().isEmpty());
    }

    private static boolean unsupported(Runnable action) {
        try { action.run(); return false; }
        catch (UnsupportedOperationException expected) { return true; }
    }

    private static Browser open(Profile profile, Path work) throws Exception {
        CompletableFuture<Void> loaded = new CompletableFuture<>();
        BrowserOptions.Builder builder = BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300)
                .listener(event -> { if (event instanceof BrowserEvent.LoadFinished) loaded.complete(null); });
        if (profile != null) builder.profile(profile).runtimeDirectory(work);
        Browser browser = Browser.launch(builder.build());
        loaded.get(30, TimeUnit.SECONDS);
        return browser;
    }

    /** persist() then a full engine restart on the same profile: persistent cookie survives, session cookie does not. */
    private static void restart(Path work) throws Exception {
        Profile profile = Profiles.at(work.resolve("profiles")).newProfile("cookies");
        Timestamp expires = Timestamp.fromInstant(Instant.now().plusSeconds(86400));
        Browser first = open(profile, work);
        try {
            CookieStore store = first.network().cookies();
            store.deleteAll();
            store.set(Cookie.newBuilder("restart.test").name("durable").value("d").path("/")
                    .expirationTime(expires).build());
            store.set(Cookie.newBuilder("restart.test").name("session").value("s").path("/").build());
            store.persist();
        } finally {
            first.close();
        }
        Browser second = open(profile, work);
        try {
            List<Cookie> after = second.network().cookies().cookies();
            System.out.println("OBSERVED after restart = " + describe(after));
            check("persistent cookie survives restart after persist()", named(after, "durable", "/") != null
                    && named(after, "durable", "/").value().equals("d"));
            check("session cookie gone after restart", named(after, "session", "/") == null);
            second.network().cookies().deleteAll();
        } finally {
            second.close();
        }
    }

    public static void main(String[] args) throws Exception {
        Browser browser = open(null, null);
        try {
            run(browser.network().cookies());
        } finally {
            browser.close();
        }
        Path work = Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-cookie-store");
        if (Files.exists(work)) {
            try (var paths = Files.walk(work)) {
                paths.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
        Files.createDirectories(work);
        restart(work);
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
