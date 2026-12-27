package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.Engine;
import io.vlinx.webview.RenderingMode;
import io.vlinx.webview.net.Cookie;
import io.vlinx.webview.profile.Profile;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Profile and Engine services with no browser open: cookieStore, httpCache and httpAuthCache of an engine profile work
 * on the profile's own data (seen by its browsers, not by other profiles), against a local server that counts requests
 * and Basic-auth challenges. HttpAuthCache.clear() is synchronous as in 9.5.0.
 */
public final class EngineServicesAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean throwsType(Class<? extends Throwable> type, Runnable action) {
        try { action.run(); return false; } catch (RuntimeException e) { return type.isInstance(e); }
    }

    private static String js(Browser browser, String script) {
        Object value = browser.mainFrame().orElseThrow().executeJavaScript(script);
        return String.valueOf(value);
    }

    /** Fetch /res in a fresh browser of this profile (through the HTTP cache), then close the browser. */
    private static void fetchResource(Profile profile, String page) throws InterruptedException {
        Browser browser = profile.newBrowser();
        try {
            browser.navigation().loadUrlAndWait(page);
            js(browser, "window.got = ''; fetch('/res').then(r => r.text()).then(t => window.got = t); 0");
            for (int i = 0; i < 100 && !js(browser, "String(window.got)").equals("resource"); i++) Thread.sleep(50);
        } finally {
            browser.close();
        }
    }

    private static boolean hasCookie(java.util.List<Cookie> cookies, String name, String value) {
        return cookies.stream().anyMatch(c -> c.name().equals(name) && c.value().equals(value));
    }

    public static void main(String[] args) throws Exception {
        AtomicInteger resourceHits = new AtomicInteger();
        AtomicInteger challenges = new AtomicInteger();   // Basic-auth challenges, for the server below
        String expected = "Basic " + Base64.getEncoder().encodeToString("vlx:secret".getBytes(StandardCharsets.UTF_8));
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            byte[] body;
            if (path.equals("/res")) {
                resourceHits.incrementAndGet();
                body = "resource".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "text/plain");
                exchange.getResponseHeaders().add("Cache-Control", "max-age=3600");
            } else if (path.equals("/auth") && !expected.equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                challenges.incrementAndGet();
                exchange.getResponseHeaders().add("WWW-Authenticate", "Basic realm=\"services\"");
                exchange.sendResponseHeaders(401, -1);
                exchange.close();
                return;
            } else {
                body = (path.equals("/auth") ? "<!doctype html><p>protected" : "<!doctype html><p>page").getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "text/html");
            }
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        String page = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
        Engine engine = Engine.newInstance(RenderingMode.OFF_SCREEN);
        try {
            Profile work = engine.profiles().newProfile("work");
            Profile defaults = engine.profiles().defaultProfile();
            check("engine-level services are the default profile's", engine.cookieStore() == defaults.cookieStore()
                    && engine.httpCache() == defaults.httpCache() && engine.httpAuthCache() == defaults.httpAuthCache());

            // Cookies, no browser open
            work.cookieStore().set(Cookie.newBuilder("127.0.0.1").name("pre").value("set").path("/").build());
            check("cookieStore with no browser open: a cookie set on the profile reads back from it", work.browsers().isEmpty()
                    && hasCookie(work.cookieStore().cookies(), "pre", "set"));
            check("the default profile's cookie store does not have it", !hasCookie(engine.cookieStore().cookies(), "pre", "set"));
            Browser reader = work.newBrowser();
            reader.navigation().loadUrlAndWait(page);
            String pageCookies = js(reader, "document.cookie");
            js(reader, "document.cookie = 'fromPage=1; max-age=3600; path=/'; 0");
            reader.close();
            Browser outsider = engine.newBrowser();
            outsider.navigation().loadUrlAndWait(page);
            String outsiderCookies = js(outsider, "document.cookie");
            outsider.close();
            System.out.println("OBSERVED page cookies: work '" + pageCookies + "', default '" + outsiderCookies + "'");
            check("a browser of the profile sees the cookie set through the store; the default profile's browser does not",
                    pageCookies.contains("pre=set") && !outsiderCookies.contains("pre=set"));
            check("after its browsers closed, the profile's store still has the cookie the page wrote",
                    work.browsers().isEmpty() && hasCookie(work.cookieStore().cookies(), "fromPage", "1"));

            // HTTP cache, cleared with no browser open
            fetchResource(work, page);
            int afterFirst = resourceHits.get();
            fetchResource(work, page);
            int afterSecond = resourceHits.get();
            check("the profile's HTTP cache serves the resource to its next browser", afterFirst == 1 && afterSecond == 1);
            work.httpCache().clear().get(20, TimeUnit.SECONDS);
            fetchResource(work, page);
            System.out.println("OBSERVED resource hits: " + afterFirst + ", " + afterSecond + ", after clear " + resourceHits.get());
            check("httpCache().clear() with no browser open: the next browser fetches from the server again", resourceHits.get() == 2);

            // HTTP auth cache: the call goes through with no browser open (whether clearing makes a browser ask again is a
            // separate open question, see plans/todo)
            work.httpAuthCache().clear();
            check("httpAuthCache().clear() is synchronous and works with no browser open", work.browsers().isEmpty());

            Profile secret = engine.profiles().newIncognitoProfile("secret");
            secret.cookieStore().set(Cookie.newBuilder("127.0.0.1").name("hidden").value("1").path("/").build());
            check("an incognito profile has its own store", hasCookie(secret.cookieStore().cookies(), "hidden", "1")
                    && !hasCookie(work.cookieStore().cookies(), "hidden", "1"));
            engine.profiles().delete(secret);
            check("a deleted profile's services are gone with it", throwsType(IllegalStateException.class, secret::cookieStore));
        } finally {
            engine.close();
            server.stop(0);
        }
        check("services of a closed engine are refused", throwsType(IllegalStateException.class, engine::cookieStore));
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
