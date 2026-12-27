package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.navigation.Navigation;
import io.vlinx.webview.net.Cookie;
import io.vlinx.webview.net.Network;
import io.vlinx.webview.net.callback.CanGetCookiesCallback;
import io.vlinx.webview.net.callback.CanSetCookieCallback;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

/** CanSetCookieCallback / CanGetCookiesCallback against a local server that sets and echoes cookies. */
public final class CookieCallbacksAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    public static void main(String[] args) throws Exception {
        AtomicReference<String> lastCookieHeader = new AtomicReference<>("");
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            lastCookieHeader.set(String.valueOf(exchange.getRequestHeaders().getFirst("Cookie")));
            if (path.startsWith("/set")) {
                exchange.getResponseHeaders().add("Set-Cookie", "keep" + path.substring(4) + "=1; Path=/; HttpOnly");
                exchange.getResponseHeaders().add("Set-Cookie", "drop" + path.substring(4) + "=2; Path=/");
            }
            byte[] body = "<!doctype html><p>ok".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).build());
        Navigation nav = browser.navigation();
        Network network = browser.network();
        try {
            // CanSetCookie: block cookies whose name starts with "drop".
            List<CanSetCookieCallback.Params> setAsked = new CopyOnWriteArrayList<>();
            network.set(CanSetCookieCallback.class, p -> {
                setAsked.add(p);
                return p.cookie().name().startsWith("drop") ? CanSetCookieCallback.Response.cannot() : CanSetCookieCallback.Response.can();
            });
            nav.loadUrlAndWait(base + "/set1");
            nav.loadUrlAndWait(base + "/check");
            System.out.println("OBSERVED after set1 server saw: " + lastCookieHeader.get());
            check("CanSetCookieCallback.Response.can keeps the cookie, cannot drops it",
                    lastCookieHeader.get().contains("keep1=1") && !lastCookieHeader.get().contains("drop1"));
            CanSetCookieCallback.Params keep = setAsked.stream().filter(p -> p.cookie().name().equals("keep1")).findFirst().orElse(null);
            check("CanSetCookieCallback.Params.url and cookie fields", keep != null && keep.url().equals(base + "/set1")
                    && keep.cookie().value().equals("1") && keep.cookie().isHttpOnly() && keep.cookie().path().equals("/"));

            network.set(CanSetCookieCallback.class, p -> { throw new IllegalStateException("boom"); });
            nav.loadUrlAndWait(base + "/set2");
            nav.loadUrlAndWait(base + "/check");
            check("CanSetCookieCallback throwing -> can", lastCookieHeader.get().contains("drop2=2"));
            network.remove(CanSetCookieCallback.class);

            // CanGetCookies: keep "keep1" out of requests.
            List<CanGetCookiesCallback.Params> getAsked = new CopyOnWriteArrayList<>();
            network.set(CanGetCookiesCallback.class, p -> {
                getAsked.add(p);
                return p.cookies().stream().anyMatch(c -> c.name().equals("keep1"))
                        ? CanGetCookiesCallback.Response.cannot() : CanGetCookiesCallback.Response.can();
            });
            nav.loadUrlAndWait(base + "/check2");
            System.out.println("OBSERVED with CanGetCookies server saw: " + lastCookieHeader.get());
            check("CanGetCookiesCallback.Response.cannot keeps a cookie off the request, can sends the rest",
                    !lastCookieHeader.get().contains("keep1") && lastCookieHeader.get().contains("keep2=1"));
            CanGetCookiesCallback.Params got = getAsked.stream().filter(p -> p.url().equals(base + "/check2")).findFirst().orElse(null);
            check("CanGetCookiesCallback.Params.url and cookies", got != null && !got.cookies().isEmpty()
                    && got.cookies().get(0) instanceof Cookie);
            network.set(CanGetCookiesCallback.class, p -> { throw new IllegalStateException("boom"); });
            nav.loadUrlAndWait(base + "/check3");
            check("CanGetCookiesCallback throwing -> can", lastCookieHeader.get().contains("keep1=1"));
            network.remove(CanGetCookiesCallback.class);
            nav.loadUrlAndWait(base + "/check4");
            check("after remove all cookies are sent", lastCookieHeader.get().contains("keep1=1") && lastCookieHeader.get().contains("keep2=1"));
        } finally {
            browser.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
