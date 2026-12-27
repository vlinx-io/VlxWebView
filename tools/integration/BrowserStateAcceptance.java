package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.frame.Frame;
import io.vlinx.webview.navigation.Navigation;
import io.vlinx.webview.net.UserAgentBrand;
import io.vlinx.webview.net.UserAgentData;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/** Browser's synchronous JxBrowser-shaped getters: url, title, mainFrame, frames, focusedFrame, userAgent(Data). */
public final class BrowserStateAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    public static void main(String[] args) throws Exception {
        List<String> agents = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            agents.add(path + " " + exchange.getRequestHeaders().getFirst("User-Agent"));
            String body = path.equals("/child")
                    ? "<!doctype html><input id=c autofocus>"
                    : "<!doctype html><title>State page</title><p>main</p><iframe id=f src=\"/child\"></iframe>";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).build());
        Navigation nav = browser.navigation();
        try {
            nav.loadUrlAndWait(base + "/page");
            Thread.sleep(500);
            check("url() is the loaded page", browser.url().equals(base + "/page"));
            check("title() is the document title", browser.title().equals("State page"));
            Frame main = browser.mainFrame().orElse(null);
            check("mainFrame() is present and is the main frame", main != null && main.isMainFrame());

            List<Frame> frames = browser.frames();
            System.out.println("OBSERVED frames " + frames.size());
            check("frames() lists main and child, main first", frames.size() == 2 && frames.get(0).equals(main) && !frames.get(1).isMainFrame());
            check("frames() returns a list of Frame, synchronously", frames.get(1).executeJavaScriptAsync("location.pathname").get(5, TimeUnit.SECONDS).equals("/child"));

            browser.setFocus(true).get(5, TimeUnit.SECONDS);
            frames.get(1).executeJavaScriptAsync("document.getElementById('c').focus(); 1").get(5, TimeUnit.SECONDS);
            Thread.sleep(300);
            Frame focused = browser.focusedFrame().orElse(null);
            check("focusedFrame() is the child frame holding focus", focused != null && focused.equals(frames.get(1)));
            browser.executeJavaScript("window.focus(); document.body.tabIndex = 0; document.body.focus(); 1").get(5, TimeUnit.SECONDS);
            Thread.sleep(300);
            check("focusedFrame() follows focus back to the main frame", browser.focusedFrame().orElse(null) != null
                    && browser.focusedFrame().get().equals(main));

            String original = browser.userAgent();
            check("userAgent() returns the engine user agent synchronously", original.contains("Chrome/"));
            browser.userAgent("VlxState/1.0");
            check("userAgent(String) applies to page and getter", browser.userAgent().equals("VlxState/1.0"));
            agents.clear();
            nav.loadUrlAndWait(base + "/page");
            check("userAgent(String) applies to requests", agents.stream().anyMatch(a -> a.startsWith("/page VlxState/1.0")));
            UserAgentData data = UserAgentData.newBuilder().addBrand(UserAgentBrand.create("VlxBrand", "7")).platform("macOS").build();
            browser.userAgentData(data);
            check("userAgentData() returns what was set", browser.userAgentData() == data);
            nav.loadUrlAndWait(base + "/page");
            Object brands = browser.executeJavaScript("navigator.userAgentData.brands.map(b => b.brand + '/' + b.version).join(',')").get(5, TimeUnit.SECONDS);
            check("userAgentData(UserAgentData) reaches navigator.userAgentData", String.valueOf(brands).contains("VlxBrand/7")
                    && browser.userAgent().equals("VlxState/1.0"));
            UserAgentData other = UserAgentData.newBuilder().addBrand(UserAgentBrand.create("Other", "3")).platform("macOS").build();
            browser.userAgent("VlxState/2.0", other);
            nav.loadUrlAndWait(base + "/page");
            Object brands2 = browser.executeJavaScript("navigator.userAgentData.brands.map(b => b.brand + '/' + b.version).join(',')").get(5, TimeUnit.SECONDS);
            check("userAgent(String, UserAgentData) sets both", browser.userAgent().equals("VlxState/2.0") && String.valueOf(brands2).contains("Other/3")
                    && browser.userAgentData() == other);
            browser.userAgent("");
            check("userAgent(\"\") restores the engine default", browser.userAgent().equals(original));

            boolean onReader;
            java.util.concurrent.CompletableFuture<Boolean> fromCallback = new java.util.concurrent.CompletableFuture<>();
            browser.on(io.vlinx.webview.browser.event.TitleChanged.class, e -> {
                System.out.println("OBSERVED observer thread " + Thread.currentThread().getName());
                try { browser.frames(); fromCallback.complete(false); } catch (IllegalStateException ex) { fromCallback.complete(true); }
            });
            browser.executeJavaScript("document.title = 'changed'; 1").get(5, TimeUnit.SECONDS);
            onReader = fromCallback.get(10, TimeUnit.SECONDS);
            check("synchronous getters refuse to block on the event thread (would deadlock)", onReader);
        } finally {
            browser.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
