package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.dom.Document;
import io.vlinx.webview.dom.InputElement;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Checks actual input types and checked guards on an owned real renderer page. */
public final class DomInputTypeAcceptance {
    private static int checks;
    private static void check(String label, boolean ok) {
        if (!ok) throw new AssertionError(label);
        checks++; System.out.println("PASS " + label);
    }
    private static void rejects(String label, Runnable action) {
        try { action.run(); throw new AssertionError(label); }
        catch (IllegalStateException expected) { check(label, true); }
    }
    public static void main(String[] args) throws Exception {
        Path work = Path.of(args[1]); Files.createDirectory(work);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            StringBuilder html = new StringBuilder("<!doctype html><title>owned input types</title><input id='default'>");
            for (String type : List.of("text", "password", "email", "search", "tel", "url", "number", "checkbox", "radio")) {
                html.append("<input id='").append(type).append("' type='").append(type).append("'>");
            }
            byte[] body = html.toString().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/html; charset=UTF-8");
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) { output.write(body); }
        });
        server.start(); CompletableFuture<Void> loaded = new CompletableFuture<>();
        try (Browser browser = Browser.launch(BrowserOptions.builder().hostExecutable(Path.of(args[0]))
                .runtimeDirectory(work.resolve("runtime")).instanceId("inputs").size(128, 128)
                .url("http://127.0.0.1:" + server.getAddress().getPort() + "/")
                .listener(event -> { if (event instanceof BrowserEvent.LoadFinished) loaded.complete(null); }).build())) {
            loaded.get(15, TimeUnit.SECONDS);
            Document doc = browser.mainFrame().orElseThrow().document().orElseThrow();
            for (String type : List.of("default", "text", "password", "email", "search", "tel", "url", "number")) {
                InputElement input = (InputElement) doc.findElementById(type).orElseThrow();
                check("isTextField " + type, input.isTextField() == (type.equals("default") || type.equals("text")));
                rejects("isChecked " + type, input::isChecked);
                rejects("check " + type, input::check);
                rejects("uncheck " + type, input::uncheck);
            }
            for (String type : List.of("checkbox", "radio")) {
                InputElement input = (InputElement) doc.findElementById(type).orElseThrow();
                check("not text " + type, !input.isTextField());
                check("initial unchecked " + type, !input.isChecked());
                input.check(); check("checked " + type, input.isChecked());
                input.uncheck(); check("unchecked " + type, !input.isChecked());
            }
        } finally { server.stop(0); }
        System.out.println("RESULT " + checks + "/0");
    }
}
