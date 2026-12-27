package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.Engine;
import io.vlinx.webview.RenderingMode;
import io.vlinx.webview.browser.event.BrowserClosed;
import io.vlinx.webview.engine.event.EngineClosed;
import io.vlinx.webview.engine.event.EngineCrashed;
import io.vlinx.webview.engine.event.EngineEvent;
import io.vlinx.webview.net.proxy.CustomProxyConfig;
import io.vlinx.webview.net.proxy.SystemProxyConfig;
import io.vlinx.webview.profile.Profile;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

/**
 * Engine and Profile proxy with no browser open (a profile's custom proxy carries its browsers' requests, other profiles
 * stay direct), and the engine events: EngineClosed once on close(); when the host process is killed, EngineCrashed with
 * its exit code, then EngineClosed, the engine's browsers are closed and its directory with the host log is kept.
 */
public final class EngineEventsAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean throwsType(Class<? extends Throwable> type, Runnable action) {
        try { action.run(); return false; } catch (RuntimeException e) { return type.isInstance(e); }
    }

    private static boolean waitFor(BooleanSupplier condition, long millis) throws InterruptedException {
        long deadline = System.currentTimeMillis() + millis;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) return true;
            Thread.sleep(50);
        }
        return condition.getAsBoolean();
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

    private static String pageText(Browser browser, String url) {
        browser.navigation().loadUrlAndWait(url);
        Object text = browser.mainFrame().orElseThrow().executeJavaScript("document.body ? document.body.innerText : ''");
        return String.valueOf(text).trim();
    }

    public static void main(String[] args) throws Exception {
        List<String> seen = new CopyOnWriteArrayList<>();
        ServerSocket proxyServer = fakeProxy(seen);
        HttpServer target = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        target.createContext("/", exchange -> {
            byte[] bytes = "<!doctype html><p>direct".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        target.start();
        String page = "http://127.0.0.1:" + target.getAddress().getPort() + "/";
        try {
            Engine engine = Engine.newInstance(RenderingMode.OFF_SCREEN);
            Runtime.getRuntime().addShutdownHook(new Thread(engine::close));
            List<EngineEvent> events = new CopyOnWriteArrayList<>();
            engine.on(EngineClosed.class, events::add);
            engine.on(EngineCrashed.class, events::add);
            Profile work = engine.profiles().newProfile("work");

            work.proxy().config(CustomProxyConfig.newInstance("http=127.0.0.1:" + proxyServer.getLocalPort(), "<-loopback>"));
            check("Profile.proxy() with no browser open: the custom config reads back; the engine (default profile) keeps the system proxy",
                    work.browsers().isEmpty() && work.proxy().config() instanceof CustomProxyConfig
                            && engine.proxy().config() instanceof SystemProxyConfig);
            Browser viaWork = work.newBrowser();
            String throughWork = pageText(viaWork, page);
            Browser viaDefault = engine.newBrowser();
            String throughDefault = pageText(viaDefault, page);
            System.out.println("OBSERVED work profile '" + throughWork + "', default profile '" + throughDefault + "', proxy saw " + seen);
            check("the profile's browsers go through its proxy; the default profile's browsers go direct",
                    throughWork.equals("via proxy") && throughDefault.equals("direct")
                            && seen.stream().filter(line -> line.equals("GET " + page + " HTTP/1.1")).count() == 1);

            engine.close();
            check("close(): one EngineClosed for this engine, no EngineCrashed", events.size() == 1
                    && events.get(0) instanceof EngineClosed && events.get(0).engine() == engine);

            Engine doomed = Engine.newInstance(RenderingMode.OFF_SCREEN);
            Path directory = doomed.directory();
            List<EngineEvent> doomedEvents = new CopyOnWriteArrayList<>();
            doomed.on(EngineCrashed.class, doomedEvents::add);
            doomed.on(EngineClosed.class, doomedEvents::add);
            Browser inside = doomed.newBrowser();
            List<BrowserClosed> browserClosed = new CopyOnWriteArrayList<>();
            inside.on(BrowserClosed.class, browserClosed::add);
            pageText(inside, page);
            long pid = doomed.hostProcessId();
            ProcessHandle.of(pid).orElseThrow().destroyForcibly();
            check("killing the host: EngineCrashed then EngineClosed", waitFor(() -> doomedEvents.size() == 2, 10000)
                    && doomedEvents.get(0) instanceof EngineCrashed && doomedEvents.get(1) instanceof EngineClosed
                    && doomedEvents.get(0).engine() == doomed);
            int exitCode = ((EngineCrashed) doomedEvents.get(0)).exitCode();
            System.out.println("OBSERVED EngineCrashed.exitCode " + exitCode);
            // destroyForcibly: SIGKILL (137) on macOS and Linux, TerminateProcess with exit code 1 on Windows
            int killed = System.getProperty("os.name").startsWith("Windows") ? 1 : 137;
            check("EngineCrashed.exitCode is the host's exit code (killed: " + killed + ")", exitCode == killed);
            check("after the crash the engine is closed, its browser too, and it opens no browsers",
                    doomed.isClosed() && waitFor(() -> browserClosed.size() == 1 && inside.isClosed(), 5000)
                            && throwsType(IllegalStateException.class, doomed::newBrowser));
            check("the crashed engine keeps its directory with the host log for diagnosis", Files.isRegularFile(directory.resolve("host.log")));
            doomed.close();
            check("close() after a crash does nothing more", doomedEvents.size() == 2);
            try (var walk = Files.walk(directory)) {   // the test's own crash leftovers
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        } finally {
            target.stop(0);
            proxyServer.close();
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
