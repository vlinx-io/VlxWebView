package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.navigation.Navigation;
import io.vlinx.webview.navigation.callback.ShowHttpErrorPageCallback;
import io.vlinx.webview.navigation.callback.ShowNetErrorPageCallback;
import io.vlinx.webview.net.HttpStatus;
import io.vlinx.webview.net.NetError;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * ShowNetErrorPageCallback / ShowHttpErrorPageCallback on real failures: a refused connection and an empty-body 404.
 * The page content, the address and the history entry are checked after each answer.
 */
public final class ErrorPageAcceptance {
    private static int checks;
    private static Browser browser;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean throwsType(Class<? extends Throwable> type, Runnable action) {
        try { action.run(); return false; } catch (RuntimeException e) { return type.isInstance(e); }
    }

    private static String js(String script) {
        Object value = browser.mainFrame().orElseThrow().executeJavaScript(script);
        return String.valueOf(value);
    }

    /** Load a URL that fails; the wait itself reports the failure, which is expected here. */
    private static void loadFailing(String url) {
        try {
            browser.navigation().loadUrlAndWait(url);
        } catch (RuntimeException expected) {
            // the navigation fails; the error page loads after it
        }
    }

    /** Wait until the page body text satisfies the check, or give up after a few seconds and return what is there. */
    private static String bodyWhen(java.util.function.Predicate<String> ready) throws InterruptedException {
        String text = "";
        for (int i = 0; i < 100; i++) {
            try {
                text = js("document.body ? document.body.innerText : ''");
            } catch (RuntimeException notYet) {
                text = "";
            }
            if (ready.test(text)) return text;
            Thread.sleep(50);
        }
        return text;
    }

    private static String currentEntryUrl() {
        Navigation navigation = browser.navigation();
        return navigation.entryAtIndex(navigation.currentEntryIndex()).url();
    }

    public static void main(String[] args) throws Exception {
        check("Response.show(null) -> NPE, show(\"\") -> IAE", throwsType(NullPointerException.class, () -> ShowNetErrorPageCallback.Response.show(null))
                && throwsType(IllegalArgumentException.class, () -> ShowNetErrorPageCallback.Response.show(""))
                && throwsType(NullPointerException.class, () -> ShowHttpErrorPageCallback.Response.show(null))
                && throwsType(IllegalArgumentException.class, () -> ShowHttpErrorPageCallback.Response.show("")));
        check("showDefault() carries no HTML; show(html) carries it", ShowNetErrorPageCallback.Response.showDefault().html().isEmpty()
                && ShowHttpErrorPageCallback.Response.show("<p>x").html().orElseThrow().equals("<p>x"));

        int closedPort;
        try (ServerSocket socket = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            closedPort = socket.getLocalPort();
        }
        String refused = "http://127.0.0.1:" + closedPort + "/offline";
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            byte[] body = path.equals("/with-body") ? "<p id=server>server error body</p>".getBytes(StandardCharsets.UTF_8) : new byte[0];
            int status = path.equals("/gone") ? 410 : path.equals("/with-body") ? 500 : 404;
            exchange.getResponseHeaders().add("Content-Type", "text/html");
            exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
            if (body.length > 0) exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();

        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(600, 400).build());
        try {
            Navigation navigation = browser.navigation();
            loadFailing(refused);
            String engineDefault = bodyWhen(t -> t.contains("refused"));
            System.out.println("OBSERVED no callback: " + engineDefault.replace('\n', ' ').substring(0, Math.min(80, engineDefault.length())));
            // browser.url() follows the address-change events, which can trail the page text by a moment on a slow machine
            long since = System.currentTimeMillis();
            for (int i = 0; i < 100 && !browser.url().equals(refused); i++) Thread.sleep(50);
            String defaultAddress = browser.url();
            System.out.println("OBSERVED default address " + defaultAddress + " entry " + currentEntryUrl()
                    + " (after " + (System.currentTimeMillis() - since) + " ms)");
            check("no callback: the engine's own error page, and browser.url() is the failed URL", engineDefault.contains("refused")
                    && defaultAddress.equals(refused));

            List<String> netAsked = new CopyOnWriteArrayList<>();
            ShowNetErrorPageCallback net = params -> {
                netAsked.add(params.url() + " " + params.error());
                return ShowNetErrorPageCallback.Response.show("<title>Offline</title><h1 id=custom>\u79bb\u7ebf \"quoted\"\nline</h1>");
            };
            check("set returns the previous callback (none); get reads it back", navigation.set(ShowNetErrorPageCallback.class, net) == null
                    && navigation.get(ShowNetErrorPageCallback.class).orElseThrow() == net);
            loadFailing(refused + "?again");
            String custom = bodyWhen(t -> t.contains("\u79bb\u7ebf"));
            System.out.println("OBSERVED net asked " + netAsked + " page '" + custom.replace('\n', '/') + "' title " + js("document.title"));
            check("ShowNetErrorPageCallback: asked with the URL and the error", netAsked.equals(List.of(refused + "?again " + NetError.CONNECTION_REFUSED)));
            check("show(html): the error page shows the given HTML, quotes and newlines intact",
                    custom.contains("\u79bb\u7ebf \"quoted\"") && custom.contains("line") && js("document.title").equals("Offline")
                            && js("document.getElementById('custom') != null").equals("true"));
            System.out.println("OBSERVED address " + browser.url() + " entry " + currentEntryUrl() + " entries " + navigation.entryCount());
            check("show(html): the address and the history entry stay the failed URL",
                    currentEntryUrl().equals(refused + "?again") && browser.url().equals(refused + "?again"));

            navigation.set(ShowNetErrorPageCallback.class, params -> ShowNetErrorPageCallback.Response.showDefault());
            loadFailing(refused + "?default");
            check("showDefault(): the engine's own error page", bodyWhen(t -> t.contains("refused")).contains("refused"));
            navigation.set(ShowNetErrorPageCallback.class, params -> { throw new IllegalStateException("callback failure"); });
            loadFailing(refused + "?throws");
            check("a throwing callback counts as showDefault()", bodyWhen(t -> t.contains("refused")).contains("refused"));

            List<String> httpAsked = new CopyOnWriteArrayList<>();
            navigation.set(ShowHttpErrorPageCallback.class, params -> {
                httpAsked.add(params.url() + " " + params.httpStatus().value());
                return ShowHttpErrorPageCallback.Response.show("<p id=http>custom " + params.httpStatus().value() + "</p>");
            });
            loadFailing(base + "/missing");
            String http = bodyWhen(t -> t.contains("custom 404"));
            System.out.println("OBSERVED http asked " + httpAsked + " page '" + http + "'");
            check("ShowHttpErrorPageCallback: an empty 404 asks with the URL and the status", httpAsked.equals(List.of(base + "/missing 404")));
            check("ShowHttpErrorPageCallback show(html): replaces the HTTP error page", http.contains("custom 404")
                    && currentEntryUrl().equals(base + "/missing") && browser.url().equals(base + "/missing"));
            loadFailing(base + "/gone");
            check("httpStatus() follows the server: 410", bodyWhen(t -> t.contains("custom 410")).contains("custom 410")
                    && httpAsked.get(httpAsked.size() - 1).equals(base + "/gone 410") && HttpStatus.of(410).value() == 410);
            int before = httpAsked.size();
            navigation.loadUrlAndWait(base + "/with-body");
            Thread.sleep(500);
            check("an error status with a body shows the body and does not ask", js("document.getElementById('server').textContent")
                    .equals("server error body") && httpAsked.size() == before);
            check("the net callback is not asked for HTTP errors", netAsked.size() == 1);

            navigation.set(ShowHttpErrorPageCallback.class, params -> ShowHttpErrorPageCallback.Response.showDefault());
            loadFailing(base + "/missing?default");
            String httpDefault = bodyWhen(t -> t.contains("404"));
            check("HTTP showDefault(): the engine's HTTP error page", httpDefault.contains("404") && !httpDefault.contains("custom"));

            check("remove returns the callback and stops asking", navigation.remove(ShowHttpErrorPageCallback.class) != null
                    && navigation.get(ShowHttpErrorPageCallback.class).isEmpty());
        } finally {
            browser.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
