package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.BrowserSettings;
import io.vlinx.webview.browser.event.BrowserClosed;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/**
 * BrowserSettings local storage and script window closing changed while running. Local storage: on by default;
 * disabled, window.localStorage reads null (as when the engine has it off at launch) on the current page, after a
 * reload and in a same-origin iframe; enabled again it works and the stored data is still there; disabled at launch
 * it cannot be enabled (UnsupportedOperationException). Script window closing: off by default, window.close() on a
 * page with history does nothing; allowed, window.close() closes the browser (BrowserClosed); allowed at launch it
 * cannot be revoked; allowed then disallowed, window.close() does nothing again.
 */
public final class RuntimeStorageCloseSettingsAcceptance {
    private static int checks;
    private static String base;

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

    private static String js(Browser browser, String code) {
        return String.valueOf((Object) browser.mainFrame().orElseThrow().executeJavaScript(code));
    }

    private static final String STORAGE = "(function(){var s=window.localStorage;return s===null?'null':(typeof s)+':'+s.getItem('k')})()";

    private static Browser launch(BrowserSettings settings) throws java.io.IOException {
        BrowserOptions.Builder builder = BrowserOptions.builder().hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(300, 200);
        if (settings != null) builder.settings(settings);
        return Browser.launch(builder.build());
    }

    private static boolean throwsUnsupported(Runnable action) {
        try {
            action.run();
            return false;
        } catch (UnsupportedOperationException expected) {
            return true;
        }
    }

    /** Two pages so the page has history (a page alone in its history may always close itself). */
    private static void pageWithHistory(Browser browser) {
        browser.navigation().loadUrlAndWait(base + "/one");
        browser.navigation().loadUrlAndWait(base + "/two");
    }

    private static boolean closesOnScript(Browser browser) throws Exception {
        CompletableFuture<Void> closed = new CompletableFuture<>();
        browser.on(BrowserClosed.class, e -> closed.complete(null));
        browser.mainFrame().orElseThrow().executeJavaScriptAsync("window.close()");
        try {
            closed.get(3, TimeUnit.SECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            return false;
        }
        return waitFor(() -> !browser.isAlive(), 3000);
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String html = path.equals("/frame")
                    ? "<!doctype html><title>outer</title><iframe id=f src='/inner'></iframe>"
                    : "<!doctype html><title>" + path + "</title><p>" + path;
            byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();

        Browser browser = launch(null);
        try {
            BrowserSettings settings = browser.settings();
            browser.navigation().loadUrlAndWait(base + "/one");
            js(browser, "localStorage.setItem('k','stored');'ok'");
            check("local storage on by default: works", settings.isLocalStorageEnabled() && js(browser, STORAGE).equals("object:stored"));
            settings.disableLocalStorage();
            check("disableLocalStorage: isLocalStorageEnabled false, the current page reads null",
                    !settings.isLocalStorageEnabled() && js(browser, STORAGE).equals("null"));
            browser.navigation().reload();
            check("after a reload: still null", waitFor(() -> {
                try { return js(browser, STORAGE).equals("null"); } catch (RuntimeException e) { return false; }
            }, 5000));
            browser.navigation().loadUrlAndWait(base + "/frame");
            check("a same-origin iframe reads null too", waitFor(() -> {
                try { return js(browser, "String(document.getElementById('f').contentWindow.localStorage)").equals("null"); }
                catch (RuntimeException e) { return false; }
            }, 5000));
            settings.enableLocalStorage();
            check("enableLocalStorage: works again on the current page, the stored data is still there",
                    settings.isLocalStorageEnabled() && js(browser, STORAGE).equals("object:stored"));
            browser.navigation().loadUrlAndWait(base + "/two");
            check("and on the next page", js(browser, STORAGE).equals("object:stored"));

            check("script window closing off by default", !settings.isAllowScriptsToCloseWindows());
            pageWithHistory(browser);
            check("off: window.close() on a page with history does nothing", !closesOnScript(browser) && browser.isAlive());
            settings.allowScriptsToCloseWindows();
            check("allowScriptsToCloseWindows: isAllowScriptsToCloseWindows true", settings.isAllowScriptsToCloseWindows());
            check("allowed: window.close() closes the browser (BrowserClosed)", closesOnScript(browser));
        } finally {
            if (browser.isAlive()) browser.close();
        }

        Browser revoked = launch(null);
        try {
            BrowserSettings settings = revoked.settings();
            settings.allowScriptsToCloseWindows();
            settings.disallowScriptsToCloseWindows();
            pageWithHistory(revoked);
            check("allowed then disallowed: window.close() does nothing again",
                    !settings.isAllowScriptsToCloseWindows() && !closesOnScript(revoked) && revoked.isAlive());
        } finally {
            if (revoked.isAlive()) revoked.close();
        }

        Browser fixed = launch(BrowserSettings.builder().localStorageEnabled(false).scriptsCanCloseWindows(true).build());
        try {
            BrowserSettings settings = fixed.settings();
            fixed.navigation().loadUrlAndWait(base + "/one");
            check("disabled at launch: isLocalStorageEnabled false, null, enableLocalStorage throws UnsupportedOperationException",
                    !settings.isLocalStorageEnabled() && js(fixed, STORAGE).equals("null")
                            && throwsUnsupported(settings::enableLocalStorage));
            check("allowed at launch: isAllowScriptsToCloseWindows true, disallow throws UnsupportedOperationException",
                    settings.isAllowScriptsToCloseWindows() && throwsUnsupported(settings::disallowScriptsToCloseWindows));
        } finally {
            if (fixed.isAlive()) fixed.close();
        }
        server.stop(0);
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
