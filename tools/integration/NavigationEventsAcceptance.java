package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.event.Subscription;
import io.vlinx.webview.navigation.Navigation;
import io.vlinx.webview.navigation.event.FrameDocumentLoadFinished;
import io.vlinx.webview.navigation.event.FrameLoadFailed;
import io.vlinx.webview.navigation.event.FrameLoadFinished;
import io.vlinx.webview.navigation.event.LoadFinished;
import io.vlinx.webview.navigation.event.LoadProgressChanged;
import io.vlinx.webview.navigation.event.LoadStarted;
import io.vlinx.webview.navigation.event.NavigationEvent;
import io.vlinx.webview.navigation.event.NavigationFinished;
import io.vlinx.webview.navigation.event.NavigationRedirected;
import io.vlinx.webview.navigation.event.NavigationStarted;
import io.vlinx.webview.navigation.event.NavigationStopped;
import io.vlinx.webview.net.NetError;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Navigation as Observable: the navigation.event types against a local HTTP server and a real engine. */
public final class NavigationEventsAcceptance {
    private static int checks;
    private static final List<NavigationEvent> events = new CopyOnWriteArrayList<>();

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean waitFor(java.util.function.BooleanSupplier condition) throws InterruptedException {
        for (int i = 0; i < 200; i++) {
            if (condition.getAsBoolean()) return true;
            Thread.sleep(50);
        }
        return condition.getAsBoolean();
    }

    @SuppressWarnings("unchecked")
    private static <E> List<E> of(Class<E> type) {
        return (List<E>) events.stream().filter(type::isInstance).toList();
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        String[] base = new String[1];
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            try (exchange) {
                if (path.equals("/redirect")) {
                    exchange.getResponseHeaders().add("Location", base[0] + "/target");
                    exchange.sendResponseHeaders(302, -1);
                    return;
                }
                if (path.equals("/slow")) Thread.sleep(4000);
                String body = path.equals("/parent")
                        ? "<!doctype html><title>parent</title><iframe src=\"/child\"></iframe>"
                        : "<!doctype html><title>" + path + "</title><p>" + path;
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            } catch (Exception ignored) {
                // client went away
            }
        });
        server.start();
        base[0] = "http://127.0.0.1:" + server.getAddress().getPort();

        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).build());
        Navigation nav = browser.navigation();
        try {
            Subscription all = nav.on(NavigationEvent.class, events::add);

            nav.loadUrlAndWait(base[0] + "/a");
            check("LoadFinished arrives", waitFor(() -> !of(LoadFinished.class).isEmpty()));
            check("LoadStarted arrives", !of(LoadStarted.class).isEmpty());
            NavigationStarted started = of(NavigationStarted.class).stream().filter(e -> e.url().endsWith("/a")).findFirst().orElse(null);
            check("NavigationStarted.url / isInMainFrame / isSameDocument", started != null && started.isInMainFrame() && !started.isSameDocument());
            NavigationFinished finished = of(NavigationFinished.class).stream().filter(e -> e.url().endsWith("/a")).findFirst().orElse(null);
            System.out.println("OBSERVED finished " + finished);
            check("NavigationFinished for a normal load: committed, main frame, no error", finished != null && finished.hasCommitted()
                    && finished.isInMainFrame() && !finished.isSameDocument() && !finished.isFragmentNavigation()
                    && !finished.isServerRedirect() && !finished.isErrorPage() && finished.error() == NetError.OK);
            check("NavigationFinished.frame is the main frame", finished.frame().equals(browser.mainFrame().orElseThrow()));
            List<LoadProgressChanged> progress = of(LoadProgressChanged.class);
            System.out.println("OBSERVED progress " + progress.stream().map(LoadProgressChanged::progress).toList());
            check("LoadProgressChanged.progress within 0..1 and reaches 1", !progress.isEmpty()
                    && progress.stream().allMatch(e -> e.progress() >= 0 && e.progress() <= 1)
                    && waitFor(() -> of(LoadProgressChanged.class).stream().anyMatch(e -> e.progress() == 1.0)));
            check("NavigationEvent.navigation is the Navigation", events.stream().allMatch(e -> e.navigation() == nav));

            events.clear();
            nav.loadUrlAndWait(base[0] + "/redirect");
            NavigationRedirected redirected = of(NavigationRedirected.class).stream().findFirst().orElse(null);
            check("NavigationRedirected.destinationUrl", redirected != null && redirected.destinationUrl().equals(base[0] + "/target"));
            check("NavigationFinished.isServerRedirect after a redirect", waitFor(() -> of(NavigationFinished.class).stream()
                    .anyMatch(e -> e.url().endsWith("/target") && e.isServerRedirect() && e.hasCommitted())));

            events.clear();
            browser.executeJavaScript("location.hash = 'part'; 1").get(5, TimeUnit.SECONDS);
            check("fragment navigation: started and finished as same-document", waitFor(() -> of(NavigationFinished.class).stream()
                    .anyMatch(e -> e.url().endsWith("#part") && e.isSameDocument() && e.isFragmentNavigation()))
                    && of(NavigationStarted.class).stream().anyMatch(e -> e.url().endsWith("#part") && e.isSameDocument()));
            events.clear();
            browser.executeJavaScript("history.pushState({}, '', '/pushed'); 1").get(5, TimeUnit.SECONDS);
            check("pushState: same-document but not a fragment navigation", waitFor(() -> of(NavigationFinished.class).stream()
                    .anyMatch(e -> e.url().endsWith("/pushed") && e.isSameDocument() && !e.isFragmentNavigation())));

            events.clear();
            nav.loadUrlAndWait(base[0] + "/parent");
            check("FrameLoadFinished for the child frame", waitFor(() -> of(FrameLoadFinished.class).stream()
                    .anyMatch(e -> e.url().endsWith("/child") && !e.frame().equals(browser.mainFrame().orElseThrow()))));
            check("FrameLoadFinished for the main frame", of(FrameLoadFinished.class).stream()
                    .anyMatch(e -> e.url().endsWith("/parent") && e.frame().equals(browser.mainFrame().orElseThrow())));
            check("FrameDocumentLoadFinished for main and child frames", waitFor(() -> of(FrameDocumentLoadFinished.class).size() >= 2)
                    && of(FrameDocumentLoadFinished.class).stream().anyMatch(e -> e.frame().equals(browser.mainFrame().orElseThrow())));

            events.clear();
            try {
                nav.loadUrlAndWait("http://does-not-exist.invalid/", Duration.ofSeconds(20));
            } catch (RuntimeException expected) {
                // NavigationException
            }
            // The finish event arrives only after the error page commits.
            waitFor(() -> of(NavigationFinished.class).stream().anyMatch(e -> e.url().contains("does-not-exist")));
            FrameLoadFailed failed = of(FrameLoadFailed.class).stream().findFirst().orElse(null);
            NavigationFinished failedNav = of(NavigationFinished.class).stream().filter(e -> e.url().contains("does-not-exist")).findFirst().orElse(null);
            System.out.println("OBSERVED failed " + failed + " / " + failedNav + " url now " + browser.url());
            check("FrameLoadFailed.url / frame / error", failed != null && failed.url().contains("does-not-exist")
                    && failed.error() == NetError.NAME_NOT_RESOLVED && failed.frame().equals(browser.mainFrame().orElseThrow()));
            check("NavigationFinished.isErrorPage / error for a failed navigation", failedNav != null && failedNav.isErrorPage()
                    && failedNav.error() == NetError.NAME_NOT_RESOLVED);
            // Like Chromium: a failed navigation that displays the engine's error page produces a single NavigationFinished event that is committed, marked as an error page, and carries the error code.
            check("a failed navigation that shows the engine's error page: one NavigationFinished, committed",
                    waitFor(() -> of(NavigationFinished.class).stream().anyMatch(e -> e.url().contains("does-not-exist") && e.hasCommitted()))
                            && of(NavigationFinished.class).stream().filter(e -> e.url().contains("does-not-exist")).count() == 1
                            && failedNav.hasCommitted());

            events.clear();
            nav.loadUrl(base[0] + "/slow");
            Thread.sleep(500);
            nav.loadUrlAndWait(base[0] + "/c");
            NavigationFinished aborted = of(NavigationFinished.class).stream().filter(e -> e.url().endsWith("/slow")).findFirst().orElse(null);
            System.out.println("OBSERVED aborted " + aborted);
            check("a navigation replaced by another: not committed, not an error page, ABORTED", aborted != null && !aborted.hasCommitted()
                    && !aborted.isErrorPage() && aborted.error() == NetError.ABORTED);
            events.clear();
            nav.loadUrl(base[0] + "/slow");
            Thread.sleep(500);
            nav.stop();
            check("NavigationStopped after stop()", waitFor(() -> !of(NavigationStopped.class).isEmpty()));

            all.unsubscribe();
            events.clear();
            nav.loadUrlAndWait(base[0] + "/b");
            Thread.sleep(300);
            check("unsubscribed: no more events", events.isEmpty());
            List<NavigationFinished> typed = new CopyOnWriteArrayList<>();
            nav.on(NavigationFinished.class, typed::add);
            nav.loadUrlAndWait(base[0] + "/c");
            check("on(NavigationFinished.class) receives only that type", waitFor(() -> !typed.isEmpty())
                    && typed.stream().allMatch(e -> e instanceof NavigationFinished));
        } finally {
            browser.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
