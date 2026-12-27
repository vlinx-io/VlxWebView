package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.navigation.Navigation;
import io.vlinx.webview.net.HttpHeader;
import io.vlinx.webview.net.NetDecision;
import io.vlinx.webview.net.NetEvent;
import io.vlinx.webview.net.Network;
import io.vlinx.webview.net.ResourceType;
import io.vlinx.webview.net.UrlRequest;
import io.vlinx.webview.net.UrlRequestStatus;
import io.vlinx.webview.net.callback.BeforeStartTransactionCallback;
import io.vlinx.webview.net.callback.BeforeUrlRequestCallback;
import io.vlinx.webview.net.event.NetworkEvent;
import io.vlinx.webview.net.event.RequestCompleted;
import io.vlinx.webview.net.event.RequestDestroyed;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/** BeforeUrlRequestCallback / BeforeStartTransactionCallback and the typed RequestCompleted / RequestDestroyed events. */
public final class NetworkCallbacksAcceptance {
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

    private static boolean waitFor(java.util.function.BooleanSupplier condition) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            if (condition.getAsBoolean()) return true;
            Thread.sleep(50);
        }
        return condition.getAsBoolean();
    }

    private static String fetch(String url, String init) {
        return browser.mainFrame().orElseThrow().executeJavaScript("fetch('" + url + "'" + (init == null ? "" : ", " + init)
                + ").then(r => r.status + ':' + r.url.replace(location.origin, '')).catch(e => 'failed')");
    }

    private static String fetchResult(String url, String init) throws Exception {
        Object value = browser.mainFrame().orElseThrow().executeJavaScriptAsync("fetch('" + url + "'" + (init == null ? "" : ", " + init)
                + ").then(r => r.text().then(t => r.status + ':' + t)).catch(e => 'failed')").get(15, TimeUnit.SECONDS);
        if (value instanceof io.vlinx.webview.js.JsPromise promise) {
            java.util.concurrent.CompletableFuture<Object> done = new java.util.concurrent.CompletableFuture<>();
            promise.then(values -> done.complete(values.length > 0 ? values[0] : null),
                    values -> done.complete(values.length > 0 ? values[0] : null));
            return String.valueOf(done.get(15, TimeUnit.SECONDS));
        }
        return String.valueOf(value);
    }

    public static void main(String[] args) throws Exception {
        check("BeforeUrlRequestCallback.Response.redirect blank IAE", throwsType(IllegalArgumentException.class,
                () -> BeforeUrlRequestCallback.Response.redirect(" ")));
        check("UrlRequestStatus values as in 9.5.0", List.of(UrlRequestStatus.values()).equals(List.of(UrlRequestStatus.UNKNOWN,
                UrlRequestStatus.URL_REQUEST_STATUS_SUCCESS, UrlRequestStatus.URL_REQUEST_STATUS_IO_PENDING,
                UrlRequestStatus.URL_REQUEST_STATUS_CANCELED, UrlRequestStatus.URL_REQUEST_STATUS_FAILED)));

        Map<String, Map<String, String>> seenHeaders = new ConcurrentHashMap<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            Map<String, String> headers = new ConcurrentHashMap<>();
            exchange.getRequestHeaders().forEach((k, v) -> headers.put(k.toLowerCase(), v.get(0)));
            seenHeaders.put(path, headers);
            exchange.getRequestBody().readAllBytes();
            byte[] body = ("body of " + path).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(path.equals("/missing") ? 404 : 200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).build());
        Navigation nav = browser.navigation();
        Network network = browser.network();
        try {
            nav.loadUrlAndWait(base + "/start");

            // Typed events.
            List<NetworkEvent> events = new CopyOnWriteArrayList<>();
            network.on(NetworkEvent.class, events::add);
            List<NetEvent> legacy = new CopyOnWriteArrayList<>();
            network.addObserver(legacy::add);
            nav.loadUrlAndWait(base + "/page");
            check("RequestCompleted for the page load", waitFor(() -> events.stream()
                    .anyMatch(e -> e instanceof RequestCompleted c && c.urlRequest().url().equals(base + "/page"))));
            RequestCompleted page = (RequestCompleted) events.stream()
                    .filter(e -> e instanceof RequestCompleted c && c.urlRequest().url().equals(base + "/page")).findFirst().orElseThrow();
            UrlRequest pr = page.urlRequest();
            System.out.println("OBSERVED completed id=" + pr.id().value() + " method=" + pr.method() + " type=" + pr.resourceType()
                    + " rx=" + pr.totalBytesReceived() + " tx=" + pr.totalBytesSent() + " code=" + page.responseCode() + " status=" + page.status());
            check("RequestCompleted.network / responseCode / status", page.network() == network && page.responseCode() == 200
                    && page.status() == UrlRequestStatus.URL_REQUEST_STATUS_SUCCESS);
            check("UrlRequest.id / url / method / resourceType", pr.id().value() != 0 && pr.method().equals("GET")
                    && pr.resourceType() == ResourceType.MAIN_FRAME);
            check("UrlRequest.totalBytesReceived is the body length", pr.totalBytesReceived() == ("body of /page").length());
            check("UrlRequest.browser", pr.browser().orElse(null) == browser);
            check("RequestDestroyed follows for the same request", waitFor(() -> events.stream()
                    .anyMatch(e -> e instanceof RequestDestroyed d && d.urlRequest().id().value() == pr.id().value() && d.network() == network)));
            check("legacy observers only get the kinds they subscribed to", legacy.isEmpty());

            events.clear();
            fetchResult(base + "/post", "{method:'POST', body:'12345'}");
            RequestCompleted post = (RequestCompleted) events.stream()
                    .filter(e -> e instanceof RequestCompleted c && c.urlRequest().url().equals(base + "/post")).findFirst().orElse(null);
            check("POST: method and totalBytesSent", post != null && post.urlRequest().method().equals("POST")
                    && post.urlRequest().totalBytesSent() == 5);
            events.clear();
            fetchResult(base + "/missing", null);
            check("404 responseCode", waitFor(() -> events.stream().anyMatch(e -> e instanceof RequestCompleted c
                    && c.urlRequest().url().endsWith("/missing") && c.responseCode() == 404)));
            events.clear();
            fetchResult("http://127.0.0.1:1/refused", null);
            check("failed request: status FAILED, responseCode 0", waitFor(() -> events.stream().anyMatch(e -> e instanceof RequestCompleted c
                    && c.urlRequest().url().contains(":1/refused") && c.status() == UrlRequestStatus.URL_REQUEST_STATUS_FAILED && c.responseCode() == 0)));

            // BeforeUrlRequestCallback.
            List<UrlRequest> asked = new CopyOnWriteArrayList<>();
            network.set(BeforeUrlRequestCallback.class, params -> {
                asked.add(params.urlRequest());
                String url = params.urlRequest().url();
                if (url.endsWith("/old")) return BeforeUrlRequestCallback.Response.redirect(base + "/new");
                if (url.endsWith("/blocked")) return BeforeUrlRequestCallback.Response.cancel();
                if (url.endsWith("/throws")) throw new IllegalStateException("boom");
                return BeforeUrlRequestCallback.Response.proceed();
            });
            String redirected = fetchResult(base + "/old", null);
            System.out.println("OBSERVED redirect " + redirected + " asked=" + asked.stream().map(UrlRequest::url).toList());
            check("redirect: the page gets the new resource", redirected.equals("200:body of /new"));
            check("cancel: the request fails", fetchResult(base + "/blocked", null).equals("failed"));
            check("throwing callback -> proceed", fetchResult(base + "/throws", null).equals("200:body of /throws"));
            check("proceed: unchanged", fetchResult(base + "/plain", null).equals("200:body of /plain"));
            UrlRequest plain = asked.stream().filter(r -> r.url().endsWith("/plain")).findFirst().orElseThrow();
            check("Params.urlRequest: url, method, resource type", plain.method().equals("GET") && plain.resourceType() == ResourceType.XHR);
            nav.loadUrlAndWait(base + "/old");
            check("navigation redirect via the callback", browser.url().equals(base + "/new"));

            // BeforeStartTransactionCallback.
            List<HttpHeader> sent = new ArrayList<>();
            network.set(BeforeStartTransactionCallback.class, params -> {
                if (!params.urlRequest().url().endsWith("/headers")) return BeforeStartTransactionCallback.Response.proceed();
                sent.addAll(params.httpHeaders());
                List<HttpHeader> replaced = new ArrayList<>();
                for (HttpHeader h : params.httpHeaders()) if (!h.name().equalsIgnoreCase("X-Drop")) replaced.add(h);
                replaced.add(HttpHeader.of("X-Added", "yes"));
                return BeforeStartTransactionCallback.Response.override(replaced);
            });
            fetchResult(base + "/headers", "{headers: {'X-Drop': 'gone', 'X-Keep': 'kept'}}");
            Map<String, String> got = seenHeaders.get("/headers");
            System.out.println("OBSERVED sent " + sent + " server " + got);
            check("Params.httpHeaders has the page's headers", sent.stream().anyMatch(h -> h.name().equalsIgnoreCase("X-Drop")));
            check("Response.override: added, kept and dropped as listed", got != null && "yes".equals(got.get("x-added"))
                    && "kept".equals(got.get("x-keep")) && !got.containsKey("x-drop"));
            seenHeaders.clear();
            fetchResult(base + "/untouched", "{headers: {'X-Drop': 'still'}}");
            check("Response.proceed leaves headers alone", "still".equals(seenHeaders.get("/untouched").get("x-drop")));

            // A user interceptor still owns its own patterns.
            network.intercept(request -> NetDecision.cancel(), "*/mine*").get(5, TimeUnit.SECONDS);
            check("user interceptor decides for its pattern", fetchResult(base + "/mine", null).equals("failed"));
            check("callbacks decide for everything else", fetchResult(base + "/old", null).equals("200:body of /new"));
            network.stopIntercepting().get(5, TimeUnit.SECONDS);

            network.remove(BeforeUrlRequestCallback.class);
            network.remove(BeforeStartTransactionCallback.class);
            check("after remove: no redirect", fetchResult(base + "/old", null).equals("200:body of /old"));
        } finally {
            browser.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
