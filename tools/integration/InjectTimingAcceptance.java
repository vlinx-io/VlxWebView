package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.EngineOptions;
import io.vlinx.webview.RenderingMode;
import io.vlinx.webview.frame.Frame;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.function.BooleanSupplier;

/**
 * Browser.injectJs() reaches every new document, whichever renderer process hosts it: a script registered right
 * after launch (before the first page's renderer has connected) runs on the next page and on every page after it,
 * same-site and cross-site, data: and http; a script added later runs in a cross-site iframe's next document (the
 * iframe lives in another renderer process); the page-facing object keeps the name given in BrowserOptions; engine
 * --disable-features from addSwitch survives next to the host's own (the renderer command line has both).
 */
public final class InjectTimingAcceptance {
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

    private static String js(Frame frame, String code) {
        return String.valueOf((Object) frame.executeJavaScript(code));
    }

    /** The iframe's value, or "" while the iframe is being replaced (its old frame is released mid-call). */
    private static String inner(Browser browser, String code) {
        try {
            return browser.frames().size() == 2 ? js(browser.frames().get(1), code) : "";
        } catch (IllegalStateException released) {
            return "";
        }
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String body = path.startsWith("/outer")
                    ? "<p>outer<iframe id=f src='http://localhost:" + server.getAddress().getPort() + "/inner'></iframe>"
                    : "<p>" + path;
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        String a = "http://127.0.0.1:" + server.getAddress().getPort();
        String b = "http://localhost:" + server.getAddress().getPort();
        EngineOptions engine = EngineOptions.newBuilder(RenderingMode.OFF_SCREEN)
                .addSwitch("--disable-features=WebBluetooth").build();
        Browser browser = Browser.launch(BrowserOptions.builder().hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).jsObjectName("app").engine(engine).build());
        try {
            browser.injectJs("window.__first = 'yes'").get();
            StringBuilder seen = new StringBuilder();
            boolean all = true;
            for (String url : new String[] {"data:text/html,<p>1", "data:text/html,<p>2", a + "/x", a + "/y", b + "/z",
                    "data:text/html,<p>3"}) {
                browser.navigation().loadUrlAndWait(url);
                String got = js(browser.mainFrame().orElseThrow(), "String(window.__first) + '/' + typeof window.app");
                seen.append(got).append(' ');
                all &= got.equals("yes/object");
            }
            System.out.println("OBSERVED " + seen);
            check("a script registered right after launch runs on every following page, data: and http, same-site and"
                    + " cross-site, and the page object keeps its configured name", all);

            browser.navigation().loadUrlAndWait(a + "/outer");
            check("the cross-site iframe got the first script", waitFor(() -> inner(browser, "String(window.__first)").equals("yes"), 5000));
            browser.injectJs("window.__second = 'yes'").get();
            js(browser.mainFrame().orElseThrow(), "f.src = f.src + '?again'");
            check("a script added later runs in the cross-site iframe's next document (another renderer process)",
                    waitFor(() -> inner(browser, "String(window.__second)").equals("yes"), 5000));
            check("and in the main frame's next document", sleepThen(0, () -> {
                browser.navigation().loadUrlAndWait(a + "/w");
                return js(browser.mainFrame().orElseThrow(), "window.__first + window.__second").equals("yesyes");
            }));

            browser.navigation().loadUrlAndWait("chrome://version");
            String command = js(browser.mainFrame().orElseThrow(), "document.getElementById('command_line').textContent");
            System.out.println("OBSERVED " + java.util.regex.Pattern.compile("--disable-features=\\S*").matcher(command)
                    .results().map(java.util.regex.MatchResult::group).toList());
            check("addSwitch(--disable-features=...) and the host's own disabled features are merged into one list",
                    command.matches("(?s).*--disable-features=\\S*WebBluetooth.*")
                            && command.matches("(?s).*--disable-features=\\S*SpareRendererForSitePerProcess.*"));
        } finally {
            browser.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }

    private static boolean sleepThen(long millis, BooleanSupplier condition) throws InterruptedException {
        Thread.sleep(millis);
        return condition.getAsBoolean();
    }
}
