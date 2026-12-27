package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.EngineOptions;
import io.vlinx.webview.RenderingMode;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * EngineOptions.diskCacheSize: values and validation as in the 9.5.0 jar, and the effect on the engine's real disk cache:
 * twenty 1 MB cacheable responses fill the cache to about 20 MB without a limit and stay under a 2 MB limit.
 * Argument: a scratch directory (used as the user data directories, so the cache can be measured).
 */
public final class DiskCacheSizeAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean throwsType(Class<? extends Throwable> type, Runnable action) {
        try { action.run(); return false; } catch (RuntimeException e) { return type.isInstance(e); }
    }

    /** Fill the cache through a real page, close, and return the size of the engine's cache data directory. */
    private static long cacheBytes(Path userData, Long limit, String base) throws Exception {
        EngineOptions.Builder engine = EngineOptions.newBuilder(RenderingMode.OFF_SCREEN).userDataDir(userData);
        if (limit != null) engine.diskCacheSize(limit);
        Browser browser = Browser.launch(BrowserOptions.builder().hostExecutable(BrowserOptions.defaultHostExecutable())
                .engine(engine.build()).url("about:blank").size(300, 200).build());
        try {
            browser.navigation().loadUrlAndWait(base + "/");
            browser.mainFrame().orElseThrow().executeJavaScript(
                    "window.done=false;(async()=>{for(let i=0;i<20;i++){const r=await fetch('/blob'+i);await r.arrayBuffer();}done=true})();0");
            for (int i = 0; i < 200; i++) {
                Object done = browser.mainFrame().orElseThrow().executeJavaScript("String(done)");
                if ("true".equals(String.valueOf(done))) break;
                Thread.sleep(100);
            }
            Thread.sleep(3000);
        } finally {
            browser.close();
        }
        Thread.sleep(1000);
        Path cache;
        try (var walk = Files.walk(userData)) {
            cache = walk.filter(p -> p.getFileName().toString().equals("Cache_Data")).findFirst().orElseThrow();
        }
        try (var walk = Files.walk(cache)) {
            return walk.filter(Files::isRegularFile).mapToLong(p -> p.toFile().length()).sum();
        }
    }

    public static void main(String[] args) throws Exception {
        // 9.5.0 (checked against the jar): not set is empty, zero and negative are refused
        check("not set: empty", EngineOptions.newBuilder(RenderingMode.OFF_SCREEN).build().diskCacheSize().isEmpty());
        check("zero and negative -> IAE", throwsType(IllegalArgumentException.class, () -> EngineOptions.newBuilder(RenderingMode.OFF_SCREEN).diskCacheSize(0))
                && throwsType(IllegalArgumentException.class, () -> EngineOptions.newBuilder(RenderingMode.OFF_SCREEN).diskCacheSize(-1)));
        check("reads back what was set", EngineOptions.newBuilder(RenderingMode.OFF_SCREEN).diskCacheSize(2097152).build().diskCacheSize()
                .equals(Optional.of(2097152L)));

        Path root = Path.of(args[0]);
        byte[] blob = new byte[1024 * 1024];
        new java.util.Random(1).nextBytes(blob);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            boolean page = exchange.getRequestURI().getPath().equals("/");
            byte[] body = page ? "<!doctype html><p>x".getBytes() : blob;
            exchange.getResponseHeaders().add("Content-Type", page ? "text/html" : "application/octet-stream");
            exchange.getResponseHeaders().add("Cache-Control", "max-age=3600");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        try {
            long unlimited = cacheBytes(root.resolve("unlimited"), null, base);
            long limited = cacheBytes(root.resolve("limited"), 2L * 1024 * 1024, base);
            System.out.println("OBSERVED cache bytes: no limit " + unlimited + ", 2 MB limit " + limited);
            check("without a limit the twenty 1 MB responses are all cached", unlimited > 15L * 1024 * 1024);
            check("with a 2 MB limit the engine keeps the cache within it", limited > 0 && limited <= 2L * 1024 * 1024);
        } finally {
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
