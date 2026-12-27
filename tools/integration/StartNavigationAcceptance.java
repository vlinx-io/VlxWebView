package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.navigation.callback.StartNavigationCallback;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

/**
 * StartNavigationCallback: asked before every navigation (main frame, redirect, sub frame) with url / isRedirect /
 * isMainFrame; ignore() keeps the navigation from happening (the server never sees the request, the page stays);
 * a throwing callback starts it; removed, navigations go on unasked.
 */
public final class StartNavigationAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean waitFor(BooleanSupplier condition, long millis) throws InterruptedException {
        long deadline = System.currentTimeMillis() + millis;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) return true;
            Thread.sleep(50);
        }
        return condition.getAsBoolean();
    }

    private record Asked(String url, boolean redirect, boolean main) { }

    public static void main(String[] args) throws Exception {
        List<String> served = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String[] base = new String[1];
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            served.add(path);
            if (path.equals("/redirect")) {
                exchange.getResponseHeaders().add("Location", base[0] + "/b");
                exchange.sendResponseHeaders(302, -1);
                exchange.close();
                return;
            }
            String html = path.equals("/frame") ? "<!doctype html><title>frame</title><iframe src='/sub'></iframe><iframe src='/blocked-sub'></iframe>"
                    : "<!doctype html><title>" + path.substring(1) + "</title><body>" + path;
            byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        base[0] = "http://127.0.0.1:" + server.getAddress().getPort();
        Browser browser = Browser.launch(BrowserOptions.builder().hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).build());
        try {
            check("Response.start() / ignore()", StartNavigationCallback.Response.start().isStart()
                    && !StartNavigationCallback.Response.ignore().isStart());
            List<Asked> asked = new CopyOnWriteArrayList<>();
            browser.navigation().set(StartNavigationCallback.class, params -> {
                asked.add(new Asked(params.url(), params.isRedirect(), params.isMainFrame()));
                return params.url().contains("/blocked") ? StartNavigationCallback.Response.ignore()
                        : StartNavigationCallback.Response.start();
            });

            browser.navigation().loadUrlAndWait(base[0] + "/a");
            check("a main-frame navigation is asked: url, not a redirect, main frame", browser.url().endsWith("/a")
                    && asked.contains(new Asked(base[0] + "/a", false, true)));

            browser.navigation().loadUrlAndWait(base[0] + "/redirect");
            System.out.println("OBSERVED redirect asks " + asked.stream().filter(a -> a.url().endsWith("/redirect") || a.url().endsWith("/b")).toList());
            check("a redirect is asked again with isRedirect", browser.url().endsWith("/b")
                    && asked.contains(new Asked(base[0] + "/redirect", false, true)) && asked.contains(new Asked(base[0] + "/b", true, true)));

            browser.navigation().loadUrlAndWait(base[0] + "/frame");
            check("a sub-frame navigation is asked with isMainFrame false", waitFor(() -> asked.contains(new Asked(base[0] + "/sub", false, false)), 5000));
            check("ignore() on a sub frame: the server never sees it", waitFor(() -> served.contains("/sub"), 5000)
                    && asked.contains(new Asked(base[0] + "/blocked-sub", false, false)) && !served.contains("/blocked-sub"));

            boolean refused;
            try {
                browser.navigation().loadUrlAndWait(base[0] + "/blocked");
                refused = false;
            } catch (RuntimeException expected) {
                refused = true;
                System.out.println("OBSERVED loadUrlAndWait on an ignored navigation: " + expected.getMessage());
            }
            check("ignore() on the main frame: no navigation, the page stays, the server never sees it",
                    refused && browser.url().endsWith("/frame") && !served.contains("/blocked"));
            browser.mainFrame().orElseThrow().executeJavaScript("location.href = '/blocked-by-script'; 0");
            Thread.sleep(1000);
            check("a navigation started by the page is ignored too", browser.url().endsWith("/frame") && !served.contains("/blocked-by-script")
                    && asked.stream().anyMatch(a -> a.url().endsWith("/blocked-by-script")));

            browser.navigation().set(StartNavigationCallback.class, params -> { throw new IllegalStateException("boom"); });
            browser.navigation().loadUrlAndWait(base[0] + "/thrown");
            check("a throwing callback starts the navigation", browser.url().endsWith("/thrown"));

            browser.navigation().remove(StartNavigationCallback.class);
            int before = asked.size();
            browser.navigation().loadUrlAndWait(base[0] + "/blocked");
            check("removed: navigations go on unasked", browser.url().endsWith("/blocked") && served.contains("/blocked") && asked.size() == before);
        } finally {
            browser.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
