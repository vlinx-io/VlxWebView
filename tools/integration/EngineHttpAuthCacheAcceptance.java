package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.Engine;
import io.vlinx.webview.RenderingMode;
import io.vlinx.webview.net.callback.AuthenticateCallback;
import io.vlinx.webview.profile.Profile;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Engine.httpAuthCache / Profile.httpAuthCache / HttpAuthCache.clear: credentials given once through the
 * AuthenticateCallback are kept per profile (another browser of the same profile is not asked, a browser of another
 * profile is); clearing a profile's cache makes its browsers ask again, and leaves the other profile's alone.
 */
public final class EngineHttpAuthCacheAcceptance {
    private static int checks;
    private static final AtomicInteger asked = new AtomicInteger();
    private static final AtomicInteger challenges = new AtomicInteger();
    private static String page;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static Browser withCallback(Browser browser) {
        AuthenticateCallback callback = (params, tell) -> {
            asked.incrementAndGet();
            tell.authenticate("vlx", "secret");
        };
        browser.network().set(AuthenticateCallback.class, callback);
        return browser;
    }

    /** Load the protected page; return the number of times the callback was asked, after checking the page shows. */
    private static int visit(Browser browser, String query) {
        browser.navigation().loadUrlAndWait(page + "?" + query);
        Object text = browser.mainFrame().orElseThrow().executeJavaScript("document.body ? document.body.innerText : ''");
        if (!String.valueOf((Object) text).contains("protected")) throw new AssertionError("page not shown: " + text);
        return asked.get();
    }

    public static void main(String[] args) throws Exception {
        String expected = "Basic " + Base64.getEncoder().encodeToString("vlx:secret".getBytes(StandardCharsets.UTF_8));
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            if (!expected.equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                challenges.incrementAndGet();
                exchange.getResponseHeaders().add("WWW-Authenticate", "Basic realm=\"cache\"");
                exchange.sendResponseHeaders(401, -1);
                exchange.close();
                return;
            }
            byte[] body = "<p>protected".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        page = "http://127.0.0.1:" + server.getAddress().getPort() + "/auth";
        Engine engine = Engine.newInstance(RenderingMode.OFF_SCREEN);
        try {
            Profile work = engine.profiles().newProfile("work");
            Browser first = withCallback(work.newBrowser());
            check("first visit: the callback is asked once and the page shows", visit(first, "1") == 1);
            check("again in the same browser: not asked, the credentials are sent up front", visit(first, "2") == 1);
            Browser second = withCallback(work.newBrowser());
            check("another browser of the same profile: not asked (the cache is the profile's)", visit(second, "3") == 1);
            Browser other = withCallback(engine.profiles().defaultProfile().newBrowser());
            check("a browser of another profile: asked", visit(other, "4") == 2);

            int before = challenges.get();
            work.httpAuthCache().clear();
            check("Profile.httpAuthCache().clear(): the profile's browser is asked again (the server challenges again)",
                    visit(first, "5") == 3 && challenges.get() > before);
            check("after answering again: the profile's other browser is not asked", visit(second, "6") == 3);
            check("the other profile's credentials are untouched", visit(other, "7") == 3);

            engine.httpAuthCache().clear();
            check("Engine.httpAuthCache().clear(): clears the default profile's (its browser asked again)", visit(other, "8") == 4);
            check("... and not the named profile's", visit(first, "9") == 4);
            check("Engine.httpAuthCache() belongs to the default profile",
                    engine.httpAuthCache().profile() == engine.profiles().defaultProfile());
        } finally {
            engine.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
