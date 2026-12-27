package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.frame.WebStorage;
import io.vlinx.webview.js.JsArray;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;

/** Public APIs against a real renderer and an owned loopback page. */
public final class JsRangeAcceptance {
    private static int checks;
    private static void check(String label, boolean ok) {
        if (!ok) throw new AssertionError(label);
        checks++;
        System.out.println("PASS " + label);
    }
    private static void invalid(String label, Runnable operation) {
        try {
            operation.run();
            throw new AssertionError(label);
        } catch (IllegalArgumentException error) {
            check(label, true);
        } catch (CompletionException error) {
            check(label, error.getCause() instanceof IllegalArgumentException);
        }
    }
    private static void immutable(String label, Runnable operation) {
        try {
            operation.run();
            throw new AssertionError(label);
        } catch (UnsupportedOperationException expected) {
            check(label, true);
        }
    }
    public static void main(String[] args) throws Exception {
        Path work = Path.of(args[1]);
        Files.createDirectory(work);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] body = "<!doctype html><title>owned JS range</title><p>ready</p>".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) { output.write(body); }
        });
        server.start();
        CompletableFuture<Void> loaded = new CompletableFuture<>();
        try (Browser browser = Browser.launch(BrowserOptions.builder().hostExecutable(Path.of(args[0]))
                .runtimeDirectory(work.resolve("r")).instanceId("range").size(64, 64)
                .url("http://127.0.0.1:" + server.getAddress().getPort() + "/")
                .listener(event -> { if (event instanceof BrowserEvent.LoadFinished) loaded.complete(null); })
                .build())) {
            loaded.get(15, TimeUnit.SECONDS);
            WebStorage storage = browser.mainFrame().orElseThrow().localStorage();
            storage.clearAsync().get(5, TimeUnit.SECONDS);
            invalid("empty storage key(0) rejects", () -> storage.keyAsync(0).join());
            invalid("negative storage key rejects", () -> storage.keyAsync(-1).join());
            storage.putItemAsync("owned", "value").get(5, TimeUnit.SECONDS);
            check("valid storage key preserved", storage.keyAsync(0).get(5, TimeUnit.SECONDS).orElseThrow().equals("owned"));
            invalid("storage key(length) rejects", () -> storage.keyAsync(1).join());
            JsArray array = (JsArray) browser.executeJavaScript("[null,1]").get(5, TimeUnit.SECONDS);
            try {
                invalid("negative array get rejects", () -> array.get(-1));
                invalid("array get(length) rejects", () -> array.get(2));
                invalid("negative array set rejects", () -> array.set(-1, 1));
                invalid("array set above maximum rejects", () -> array.set(0x1_0000_0000L, 1));
                List<Object> list = array.toList();
                check("untyped list retains null", list.size() == 2 && list.get(0) == null);
                immutable("untyped list rejects add", () -> list.add(2));
                immutable("untyped list rejects remove", () -> list.remove(0));
                List<Integer> typed = array.toList(Integer.class);
                check("typed list retains null", typed.size() == 2 && typed.get(0) == null && typed.get(1) == 1);
                immutable("typed list rejects add", () -> typed.add(2));
                immutable("typed list rejects remove", () -> typed.remove(0));
                check("set beyond length expands with undefined gaps", array.set(4, 7)
                        && array.length() == 5 && array.get(2) == null
                        && ((Number) array.get(4)).intValue() == 7);
            } finally {
                array.close();
            }
            storage.clearAsync().get(5, TimeUnit.SECONDS);
        } finally {
            server.stop(0);
        }
        System.out.println("RESULT " + checks + "/0");
    }
}
