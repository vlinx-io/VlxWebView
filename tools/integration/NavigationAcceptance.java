package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.LoadUrlParams;
import io.vlinx.webview.ObjectClosedException;
import io.vlinx.webview.navigation.Navigation;
import io.vlinx.webview.navigation.NavigationException;
import io.vlinx.webview.navigation.TimeoutException;
import io.vlinx.webview.net.NetError;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Navigation service (browser.navigation()) against a local HTTP server and a real engine. */
public final class NavigationAcceptance {
    private static int checks;
    private static final Map<String, AtomicInteger> hits = new ConcurrentHashMap<>();
    private static final List<String> cacheHeaders = new CopyOnWriteArrayList<>();

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean throwsType(Class<? extends Throwable> type, Runnable action) {
        try { action.run(); return false; }
        catch (RuntimeException e) {
            if (!type.isInstance(e)) System.out.println("OBSERVED unexpected " + e);
            return type.isInstance(e);
        }
    }

    private static int hitsOf(String path) {
        return hits.computeIfAbsent(path, k -> new AtomicInteger()).get();
    }

    private static boolean waitFor(java.util.function.BooleanSupplier condition) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            if (condition.getAsBoolean()) return true;
            Thread.sleep(50);
        }
        return condition.getAsBoolean();
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            hits.computeIfAbsent(path, k -> new AtomicInteger()).incrementAndGet();
            String cc = exchange.getRequestHeaders().getFirst("Cache-Control");
            cacheHeaders.add(path + ":" + cc);
            if (path.equals("/slow")) {
                try { Thread.sleep(3000); } catch (InterruptedException ignored) { }
            }
            byte[] body = ("<!doctype html><title>" + path + "</title><p>" + path).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.getResponseHeaders().add("Cache-Control", "max-age=3600");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        // A server that accepts and never answers, for the timeout check.
        ServerSocket silent = new ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"));
        List<Socket> held = new CopyOnWriteArrayList<>();
        Thread holder = new Thread(() -> {
            try { while (true) held.add(silent.accept()); } catch (Exception ignored) { }
        });
        holder.setDaemon(true);
        holder.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();

        check("defaultTimeout is 45 seconds", Navigation.defaultTimeout().equals(Duration.ofSeconds(45)));
        System.setProperty(Navigation.TIMEOUT_PROPERTY, "7");
        check("defaultTimeout honours the system property", Navigation.defaultTimeout().equals(Duration.ofSeconds(7)));
        System.clearProperty(Navigation.TIMEOUT_PROPERTY);
        check("LoadUrlParams.newBuilder blank IAE", throwsType(IllegalArgumentException.class, () -> LoadUrlParams.newBuilder(" ")));

        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).build());
        Navigation nav = browser.navigation();
        try {
            check("navigation().browser() is the browser", nav.browser() == browser);
            nav.loadUrlAndWait(base + "/a");
            check("loadUrlAndWait returns after the page loaded", browser.url().endsWith("/a") && hitsOf("/a") == 1 && !nav.isLoading());
            nav.loadUrlAndWait(base + "/b", Duration.ofSeconds(10));
            check("loadUrlAndWait with timeout", browser.url().endsWith("/b"));
            nav.loadUrlAndWait(LoadUrlParams.newBuilder(base + "/c").build());
            check("loadUrlAndWait(LoadUrlParams)", browser.url().endsWith("/c"));
            nav.loadUrlAndWait(LoadUrlParams.newBuilder(base + "/d").build(), Duration.ofSeconds(10));
            check("loadUrlAndWait(LoadUrlParams, timeout)", browser.url().endsWith("/d"));
            check("blank url IAE", throwsType(IllegalArgumentException.class, () -> nav.loadUrl("  "))
                    && throwsType(IllegalArgumentException.class, () -> nav.loadUrlAndWait(" ")));
            check("non-positive timeout IAE", throwsType(IllegalArgumentException.class, () -> nav.loadUrlAndWait(base + "/a", Duration.ZERO))
                    && throwsType(IllegalArgumentException.class, () -> nav.loadUrlAndWait(LoadUrlParams.newBuilder(base + "/a").build(), Duration.ofSeconds(-1))));

            NavigationException failed = null;
            try {
                nav.loadUrlAndWait("http://does-not-exist.invalid/", Duration.ofSeconds(20));
            } catch (NavigationException e) {
                failed = e;
            }
            System.out.println("OBSERVED failure " + (failed == null ? null : failed.getMessage() + " -> " + failed.netError()));
            check("failed navigation throws NavigationException with the net error",
                    failed != null && failed.netError() == NetError.NAME_NOT_RESOLVED && failed.netError().code() == -105);
            check("loadUrlAndWait timeout -> TimeoutException", throwsType(TimeoutException.class,
                    () -> nav.loadUrlAndWait("http://127.0.0.1:" + silent.getLocalPort() + "/never", Duration.ofSeconds(1))));

            nav.loadUrl(base + "/e");
            check("loadUrl returns immediately and loads", waitFor(() -> browser.url().endsWith("/e") && !nav.isLoading()));
            nav.loadUrl(LoadUrlParams.newBuilder(base + "/f").build());
            check("loadUrl(LoadUrlParams)", waitFor(() -> browser.url().endsWith("/f") && !nav.isLoading()));
            nav.loadHtml("<!doctype html><title>inline</title><p id=x>hello html</p>");
            check("loadHtml loads a data URL", waitFor(() -> browser.url().startsWith("data:text/html") && !nav.isLoading()));
            check("loadHtml content rendered", "hello html".equals(browser.executeJavaScript("document.getElementById('x').textContent")
                    .get(5, TimeUnit.SECONDS)));
            String before = browser.url();
            nav.loadHtml("x".repeat(2 * 1024 * 1024));
            Thread.sleep(800);
            check("loadHtml over 2 MiB does nothing", browser.url().equals(before));

            // History: a, b, c, d, (failed), e, f, data -> use a fresh sequence for exact checks.
            long beforeH1 = System.currentTimeMillis();
            nav.loadUrlAndWait(base + "/h1");
            long afterH1 = System.currentTimeMillis();
            nav.loadUrlAndWait(base + "/h2");
            nav.loadUrlAndWait(base + "/h3");
            int count = nav.entryCount();
            int current = nav.currentEntryIndex();
            System.out.println("OBSERVED history count=" + count + " current=" + current);
            check("currentEntryIndex is the last entry", current == count - 1);
            check("entryAtIndex(current) is the current page", nav.entryAtIndex(current).url().endsWith("/h3")
                    && nav.entryAtIndex(current).current());
            io.vlinx.webview.NavigationEntry h1Entry = nav.entryAtIndex(current - 2);
            System.out.println("OBSERVED entry " + h1Entry);
            check("NavigationEntry.url / originalUrl", h1Entry.url().equals(base + "/h1") && h1Entry.originalUrl().equals(base + "/h1"));
            check("NavigationEntry.title is the page title", h1Entry.title().equals("/h1"));
            check("NavigationEntry.httpStatus", h1Entry.httpStatus() == 200);
            long completed = h1Entry.timestamp().toMillis();
            check("NavigationEntry.timestamp is when the load completed", completed >= beforeH1 - 1000 && completed <= afterH1 + 1000);
            check("entryAtIndex out of range IAE", throwsType(IllegalArgumentException.class, () -> nav.entryAtIndex(count))
                    && throwsType(IllegalArgumentException.class, () -> nav.entryAtIndex(-1)));
            check("canGoBack true, canGoForward false", nav.canGoBack() && !nav.canGoForward());
            nav.goBack();
            check("goBack", waitFor(() -> browser.url().endsWith("/h2") && !nav.isLoading()));
            check("canGoForward after goBack", waitFor(nav::canGoForward));
            nav.goForward();
            check("goForward", waitFor(() -> browser.url().endsWith("/h3") && !nav.isLoading()));
            nav.goToIndex(current - 2);
            check("goToIndex", waitFor(() -> browser.url().endsWith("/h1") && !nav.isLoading())
                    && nav.currentEntryIndex() == current - 2);
            check("goToIndex out of range IAE", throwsType(IllegalArgumentException.class, () -> nav.goToIndex(count))
                    && throwsType(IllegalArgumentException.class, () -> nav.goToIndex(-1)));

            int h1 = hitsOf("/h1");
            nav.reload();
            check("reload fetches the page again", waitFor(() -> hitsOf("/h1") > h1 && !nav.isLoading()));
            int h1b = hitsOf("/h1");
            cacheHeaders.clear();
            nav.reloadIgnoringCache();
            check("reloadIgnoringCache bypasses the cache", waitFor(() -> hitsOf("/h1") > h1b && !nav.isLoading())
                    && cacheHeaders.stream().anyMatch(h -> h.startsWith("/h1:") && h.contains("no-cache")));

            String stable = browser.url();
            nav.loadUrl(base + "/slow");
            check("isLoading during a slow load", waitFor(nav::isLoading));
            nav.stop();
            check("stop cancels the pending navigation", waitFor(() -> !nav.isLoading()));
            Thread.sleep(3500);
            check("stopped navigation did not commit", browser.url().equals(stable));
        } finally {
            browser.close();
        }
        check("closed browser -> ObjectClosedException", throwsType(ObjectClosedException.class, () -> nav.loadUrl(base + "/a"))
                && throwsType(ObjectClosedException.class, nav::isLoading)
                && throwsType(ObjectClosedException.class, nav::entryCount)
                && throwsType(ObjectClosedException.class, nav::goBack));
        server.stop(0);
        silent.close();
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
