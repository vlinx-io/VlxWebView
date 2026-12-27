package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.NavigationEntry;
import io.vlinx.webview.navigation.PageType;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * NavigationEntry.pageType(): a page that loaded is NORMAL, including a 404 response with a body and a data: page;
 * an address that failed to load (connection refused) is PAGE_TYPE_ERROR (the engine's error page); loading that
 * address again once it works turns the entry back to NORMAL.
 */
public final class PageTypeAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static NavigationEntry current(Browser browser) {
        return browser.navigation().entryAtIndex(browser.navigation().currentEntryIndex());
    }

    /** Load an address that fails; wait until the engine's error page has finished loading. */
    private static void loadFailing(Browser browser, String url) throws Exception {
        CompletableFuture<Void> failed = new CompletableFuture<>();
        CompletableFuture<Void> finished = new CompletableFuture<>();
        java.util.function.Consumer<BrowserEvent> listener = event -> {
            if (event instanceof BrowserEvent.LoadFailed f && f.url().equals(url)) failed.complete(null);
            if (event instanceof BrowserEvent.LoadFinished f && f.url().equals(url) && failed.isDone()) finished.complete(null);
        };
        browser.addListener(listener);
        try {
            browser.navigation().loadUrl(url);
            failed.get(10, TimeUnit.SECONDS);
            finished.get(10, TimeUnit.SECONDS);
        } finally {
            browser.removeListener(listener);
        }
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            byte[] body = ("<!doctype html><title>" + path + "</title><p>" + path).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(path.equals("/missing") ? 404 : 200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        int closedPort;
        try (ServerSocket probe = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            closedPort = probe.getLocalPort();
        }
        String refused = "http://127.0.0.1:" + closedPort + "/down";
        Browser browser = Browser.launch(BrowserOptions.builder().hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(300, 200).build());
        try {
            browser.navigation().loadUrlAndWait(base + "/ok");
            check("a page that loaded: NORMAL", current(browser).pageType() == PageType.NORMAL);
            browser.navigation().loadUrlAndWait(base + "/missing");
            NavigationEntry missing = current(browser);
            check("a 404 response with a body: NORMAL (status 404)", missing.pageType() == PageType.NORMAL && missing.httpStatus() == 404);
            browser.navigation().loadUrlAndWait("data:text/html,<p>data");
            check("a data: page: NORMAL", current(browser).pageType() == PageType.NORMAL);

            loadFailing(browser, refused);
            NavigationEntry failed = current(browser);
            System.out.println("OBSERVED failed entry " + failed);
            check("an address that failed to load (connection refused): PAGE_TYPE_ERROR", failed.url().equals(refused)
                    && failed.pageType() == PageType.PAGE_TYPE_ERROR);
            check("the earlier entries stay NORMAL", browser.navigation().entryAtIndex(browser.navigation().currentEntryIndex() - 1)
                    .pageType() == PageType.NORMAL);

            try (ServerSocket listening = new ServerSocket(closedPort, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
                HttpServer revived = HttpServer.create();
                listening.close();
                revived.bind(new InetSocketAddress("127.0.0.1", closedPort), 0);
                revived.createContext("/", exchange -> {
                    byte[] body = "<!doctype html><title>up</title><p>up".getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                    exchange.close();
                });
                revived.start();
                try {
                    browser.navigation().loadUrlAndWait(refused);
                    check("the same address once it works: NORMAL again", current(browser).pageType() == PageType.NORMAL);
                } finally {
                    revived.stop(0);
                }
            }
            check("PageType constants as 9.5.0", java.util.Arrays.toString(PageType.values()).equals("[NORMAL, PAGE_TYPE_ERROR]"));
        } finally {
            browser.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
