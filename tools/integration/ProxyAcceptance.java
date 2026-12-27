package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.net.proxy.CustomProxyConfig;
import io.vlinx.webview.net.proxy.DirectProxyConfig;
import io.vlinx.webview.net.proxy.Proxy;
import io.vlinx.webview.net.proxy.ProxyConfig;
import io.vlinx.webview.net.proxy.SystemProxyConfig;
import io.vlinx.webview.net.proxy.UrlProxyConfig;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** net.proxy.Proxy: custom rules, direct and a PAC URL, checked by whether a page actually goes through a local proxy. */
public final class ProxyAcceptance {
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

    private static String body(String url) {
        browser.navigation().loadUrlAndWait(url);
        Object text = browser.mainFrame().orElseThrow().executeJavaScript("document.body.innerText");
        return String.valueOf(text).trim();
    }

    /** A plain HTTP proxy that answers every request itself and records the request line. */
    private static ServerSocket fakeProxy(List<String> seen) throws Exception {
        ServerSocket server = new ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"));
        Thread thread = new Thread(() -> {
            while (!server.isClosed()) {
                try (Socket socket = server.accept()) {
                    BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.ISO_8859_1));
                    String line = in.readLine();
                    if (line == null) continue;
                    seen.add(line);
                    while (true) { String h = in.readLine(); if (h == null || h.isEmpty()) break; }
                    byte[] page = "<!doctype html><p>via proxy".getBytes(StandardCharsets.UTF_8);
                    OutputStream out = socket.getOutputStream();
                    out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: " + page.length + "\r\nConnection: close\r\n\r\n")
                            .getBytes(StandardCharsets.ISO_8859_1));
                    out.write(page);
                    out.flush();
                } catch (Exception ignored) {
                    // closed
                }
            }
        }, "fake-proxy");
        thread.setDaemon(true);
        thread.start();
        return server;
    }

    public static void main(String[] args) throws Exception {
        List<String> seen = new CopyOnWriteArrayList<>();
        ServerSocket proxyServer = fakeProxy(seen);
        int proxyPort = proxyServer.getLocalPort();
        HttpServer target = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        target.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            byte[] bytes = (path.equals("/proxy.pac")
                    ? "function FindProxyForURL(url, host) { return host == 'pac-via.invalid' ? 'PROXY 127.0.0.1:" + proxyPort + "' : 'DIRECT'; }"
                    : "<!doctype html><p>direct").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", path.endsWith(".pac") ? "application/x-ns-proxy-autoconfig" : "text/html");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        target.start();
        String base = "http://127.0.0.1:" + target.getAddress().getPort();
        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).build());
        try {
            Proxy proxy = browser.network().proxy();
            check("config() before anything is set: the system proxy", proxy.config() instanceof SystemProxyConfig);
            check("config(null) -> NPE", throwsType(NullPointerException.class, () -> proxy.config((CustomProxyConfig) null)));

            proxy.config(CustomProxyConfig.newInstance("http=127.0.0.1:" + proxyPort, "<-loopback>"));
            String viaCustom = body(base + "/custom");
            System.out.println("OBSERVED custom: '" + viaCustom + "' proxy saw " + seen);
            check("CustomProxyConfig: the page comes through the proxy", viaCustom.equals("via proxy")
                    && seen.stream().anyMatch(l -> l.startsWith("GET " + base + "/custom")));
            ProxyConfig read = proxy.config();
            check("config() reads back the custom rules and exceptions", read instanceof CustomProxyConfig c
                    && c.proxyRules().equals("http=127.0.0.1:" + proxyPort) && c.exceptions().equals("<-loopback>"));

            proxy.config(DirectProxyConfig.newInstance());
            seen.clear();
            String direct = body(base + "/direct");
            check("DirectProxyConfig: the page comes straight from the server", direct.equals("direct") && seen.isEmpty()
                    && proxy.config() instanceof DirectProxyConfig);

            proxy.config(UrlProxyConfig.newInstance(base + "/proxy.pac"));
            seen.clear();
            String viaPac = body("http://pac-via.invalid/page");
            String notViaPac = body(base + "/pac-direct");
            System.out.println("OBSERVED pac: '" + viaPac + "' / '" + notViaPac + "' proxy saw " + seen);
            check("UrlProxyConfig: the PAC script sends one host through the proxy and others direct", viaPac.equals("via proxy")
                    && notViaPac.equals("direct") && seen.stream().anyMatch(l -> l.startsWith("GET http://pac-via.invalid/page")));
            check("config() reads back the PAC URL", proxy.config() instanceof UrlProxyConfig u && u.proxyAutoConfigFileUrl().equals(base + "/proxy.pac"));

            // System proxy and auto-detect: with no system proxy configured locally, both should connect directly.
            // Switch back to the custom proxy first to confirm the subsequent mode stops routing through it.
            proxy.config(CustomProxyConfig.newInstance("http=127.0.0.1:" + proxyPort, "<-loopback>"));
            proxy.config(SystemProxyConfig.newInstance());
            seen.clear();
            String viaSystem = body(base + "/system");
            check("config(SystemProxyConfig): reads back, and with no system proxy the page comes straight from the server",
                    proxy.config() instanceof SystemProxyConfig && viaSystem.equals("direct") && seen.isEmpty());
            proxy.config(CustomProxyConfig.newInstance("http=127.0.0.1:" + proxyPort, "<-loopback>"));
            proxy.config(io.vlinx.webview.net.proxy.AutoDetectProxyConfig.newInstance());
            // the switch reaches the network service asynchronously, and auto-detection first looks for WPAD on
            // the network: a load right after the switch can still go the old way, so give it a few tries
            String viaAuto = "";
            for (int attempt = 0; attempt < 3; attempt++) {
                seen.clear();
                viaAuto = body(base + "/auto");
                System.out.println("OBSERVED auto attempt " + (attempt + 1) + ": '" + viaAuto + "' proxy saw " + seen);
                if (viaAuto.equals("direct") && seen.isEmpty()) break;
                Thread.sleep(1000);
            }
            check("config(AutoDetectProxyConfig): reads back, and with nothing to detect the page comes straight from the server",
                    proxy.config() instanceof io.vlinx.webview.net.proxy.AutoDetectProxyConfig && viaAuto.equals("direct") && seen.isEmpty());
        } finally {
            browser.close();
            target.stop(0);
            proxyServer.close();
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
