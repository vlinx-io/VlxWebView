package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.devtools.DevTools;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * devtools.DevTools: browser(), remoteDebuggingUrl() with and without a remote debugging port, show() and hide() of the
 * native DevTools window. Optional argument: a Swift script printing window bounds for a PID, to record where it opened.
 */
public final class DevToolsServiceAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] bytes = "<!doctype html><title>debug me</title><p>page".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        String page = "http://127.0.0.1:" + server.getAddress().getPort() + "/debug";
        Browser plain = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable()).url("about:blank").size(400, 300).build());
        Browser debuggable = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable()).url("about:blank").size(400, 300).devToolsPort(0).build());
        try {
            DevTools tools = debuggable.devTools();
            check("devTools() is the same service each time; browser() is its browser", tools == debuggable.devTools()
                    && tools.browser() == debuggable);

            plain.navigation().loadUrlAndWait(page);
            check("no remote debugging port: remoteDebuggingUrl() is empty", plain.devTools().remoteDebuggingUrl().isEmpty());

            debuggable.navigation().loadUrlAndWait(page);
            Optional<String> url = tools.remoteDebuggingUrl();
            System.out.println("OBSERVED remoteDebuggingUrl " + url.orElse("(empty)"));
            String base = debuggable.devToolsInfo().get(10, TimeUnit.SECONDS).url();
            check("remoteDebuggingUrl(): the DevTools front end on this browser's port, pointing at a page target",
                    url.isPresent() && url.get().startsWith(base) && url.get().contains("devtools/inspector.html")
                            && url.get().contains("devtools/page/"));
            HttpClient client = HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(5)).build();
            String list = client.send(HttpRequest.newBuilder(URI.create(base + "/json/list")).build(), HttpResponse.BodyHandlers.ofString()).body();
            String targetId = url.get().replaceAll(".*devtools/page/", "").replaceAll("[^A-Za-z0-9].*", "");
            check("the target it points at is this page", list.contains(targetId) && list.contains(page));
            HttpResponse<String> frontend = client.send(HttpRequest.newBuilder(URI.create(url.get())).build(), HttpResponse.BodyHandlers.ofString());
            check("the URL opens: the DevTools front end answers 200", frontend.statusCode() == 200);

            check("before show(): no DevTools window", !debuggable.hasDevTools().get(10, TimeUnit.SECONDS));
            tools.show();
            boolean open = false;
            for (int i = 0; i < 60 && !open; i++) { open = debuggable.hasDevTools().get(10, TimeUnit.SECONDS); if (!open) Thread.sleep(100); }
            check("show(): the DevTools window is open", open);
            if (args.length > 0) {
                Thread.sleep(800);
                long hostPid = ProcessHandle.current().children()
                        .filter(p -> p.info().command().orElse("").replace('\\', '/').matches(".*/vlxhost(\\.exe)?")).mapToLong(ProcessHandle::pid).max().orElse(0);
                Process bounds = new ProcessBuilder("swift", args[0], Long.toString(hostPid)).redirectErrorStream(true).start();
                System.out.println("OBSERVED windows " + new String(bounds.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim());
            }
            tools.hide();
            boolean closed = false;
            for (int i = 0; i < 60 && !closed; i++) { closed = !debuggable.hasDevTools().get(10, TimeUnit.SECONDS); if (!closed) Thread.sleep(100); }
            check("hide(): the window is gone", closed);
            tools.hide();
            check("hide() again: nothing happens", !debuggable.hasDevTools().get(10, TimeUnit.SECONDS));
        } finally {
            plain.close();
            debuggable.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
