package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.net.NetError;
import io.vlinx.webview.net.Network;
import io.vlinx.webview.net.event.RedirectResponseCodeReceived;
import io.vlinx.webview.net.event.RequestCompleted;
import io.vlinx.webview.net.event.ResponseStarted;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Typed network events ResponseStarted, RedirectResponseCodeReceived and RequestCompleted.errorCode against a local server:
 * a 302 redirect, a 200, a 404 and a refused connection.
 */
public final class NetTypedEventsAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static <T> T first(List<T> list, java.util.function.Predicate<T> match) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            for (T item : list) if (match.test(item)) return item;
            Thread.sleep(50);
        }
        return null;
    }

    public static void main(String[] args) throws Exception {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            closedPort = socket.getLocalPort();
        }
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            if (path.equals("/redir")) {
                exchange.getResponseHeaders().add("Location", "/target");
                exchange.sendResponseHeaders(302, -1);
                exchange.close();
                return;
            }
            int status = path.equals("/missing") ? 404 : 200;
            byte[] body = ("<!doctype html><p>" + path).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html");
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).build());
        try {
            Network network = browser.network();
            List<ResponseStarted> started = new CopyOnWriteArrayList<>();
            List<RedirectResponseCodeReceived> redirects = new CopyOnWriteArrayList<>();
            List<RequestCompleted> completed = new CopyOnWriteArrayList<>();
            network.on(ResponseStarted.class, started::add);
            network.on(RedirectResponseCodeReceived.class, redirects::add);
            network.on(RequestCompleted.class, completed::add);
            Thread.sleep(300);

            browser.navigation().loadUrlAndWait(base + "/redir");
            RedirectResponseCodeReceived redirect = first(redirects, r -> r.urlRequest().url().endsWith("/redir"));
            System.out.println("OBSERVED redirect " + (redirect == null ? "none" : redirect.responseCode() + " -> " + redirect.newUrl()));
            check("RedirectResponseCodeReceived: 302, the new URL, the redirected request, this network", redirect != null
                    && redirect.responseCode() == 302 && redirect.newUrl().equals(base + "/target") && redirect.network() == network);
            ResponseStarted target = first(started, s -> s.urlRequest().url().equals(base + "/target"));
            check("ResponseStarted: the target's 200, its request and this network", target != null && target.responseCode() == 200
                    && target.urlRequest().method().equals("GET") && target.network() == network);
            RequestCompleted targetDone = first(completed, c -> c.urlRequest().url().equals(base + "/target"));
            check("RequestCompleted.errorCode: OK for a successful request", targetDone != null && targetDone.errorCode() == NetError.OK
                    && targetDone.responseCode() == 200);

            browser.navigation().loadUrlAndWait(base + "/missing");
            ResponseStarted missing = first(started, s -> s.urlRequest().url().endsWith("/missing"));
            RequestCompleted missingDone = first(completed, c -> c.urlRequest().url().endsWith("/missing"));
            check("ResponseStarted: 404 is reported as a response", missing != null && missing.responseCode() == 404);
            check("RequestCompleted.errorCode: an HTTP error status is not a network error", missingDone != null
                    && missingDone.errorCode() == NetError.OK);

            String refused = "http://127.0.0.1:" + closedPort + "/gone";
            browser.mainFrame().orElseThrow().executeJavaScript("fetch('" + refused + "').catch(() => 0); 0");
            RequestCompleted refusedDone = first(completed, c -> c.urlRequest().url().equals(refused));
            System.out.println("OBSERVED refused: " + (refusedDone == null ? "none" : refusedDone.errorCode() + " " + refusedDone.status()));
            check("RequestCompleted.errorCode: CONNECTION_REFUSED for a refused connection", refusedDone != null
                    && refusedDone.errorCode() == NetError.CONNECTION_REFUSED);
            check("no ResponseStarted for the refused request", started.stream().noneMatch(s -> s.urlRequest().url().equals(refused)));
        } finally {
            browser.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
