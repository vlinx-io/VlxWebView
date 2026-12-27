package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.ObjectClosedException;
import io.vlinx.webview.dom.Node;
import io.vlinx.webview.dom.NodeType;
import io.vlinx.webview.js.JsFunction;
import io.vlinx.webview.js.JsObject;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Real JS results use the existing DOM owner, handle and release paths. */
public final class JsDomNodeBridgeAcceptance {
    private static int checks;
    private static void check(String label, boolean condition) {
        if (!condition) throw new AssertionError(label);
        checks++;
        System.out.println("PASS " + label);
    }
    private static void closed(String label, Runnable action) {
        try { action.run(); }
        catch (ObjectClosedException expected) { check(label, true); return; }
        throw new AssertionError(label);
    }
    private static Object eval(Browser browser, String script) throws Exception {
        return browser.mainFrame().orElseThrow().executeJavaScriptAsync(script).get(15, TimeUnit.SECONDS);
    }
    public static void main(String[] args) throws Exception {
        Path work = Path.of(args[1]);
        Files.createDirectory(work);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] body = "<!doctype html><title>owned JS node bridge</title><div id='owned'>payload</div>"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/html; charset=UTF-8");
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) { output.write(body); }
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        CompletableFuture<Void> first = new CompletableFuture<>();
        CompletableFuture<Void> second = new CompletableFuture<>();
        try (Browser browser = Browser.launch(BrowserOptions.builder().hostExecutable(Path.of(args[0]))
                .runtimeDirectory(work.resolve("runtime")).instanceId("js-dom-node").size(128, 128)
                .url(base + "/").listener(event -> {
                    if (event instanceof BrowserEvent.LoadFinished finished) {
                        first.complete(null);
                        if (finished.url().endsWith("/next")) second.complete(null);
                    }
                }).build())) {
            first.get(15, TimeUnit.SECONDS);
            Object value = eval(browser, "window.ownedFragment = document.createDocumentFragment()");
            check("JS fragment maps to Node", value instanceof Node);
            Node fragment = (Node) value;
            check("actual fragment type", fragment.type() == NodeType.DOCUMENT_FRAGMENT_NODE);
            check("fragment nodeValue is null", fragment.nodeValue() == null);
            check("fragment empty children", fragment.children().isEmpty());
            check("repeated JS result shares DOM identity", eval(browser, "ownedFragment") == fragment);
            Node element = (Node) eval(browser, "document.getElementById('owned')");
            check("JS element type", element.type() == NodeType.ELEMENT_NODE);
            check("JS and DOM lookups share identity", element == browser.mainFrame().orElseThrow()
                    .document().orElseThrow().findElementById("owned").orElseThrow());
            check("JS Node uses actual DOM service", element.textContent().equals("payload"));
            try (JsObject object = (JsObject) eval(browser, "({node: ownedFragment})")) {
                check("JsObject.property maps Node", object.property("node").orElseThrow() == fragment);
            }
            try (JsFunction function = (JsFunction) eval(browser, "(node => node === ownedFragment)")) {
                check("Node argument restores actual JS identity", Boolean.TRUE.equals(function.invoke(null, fragment)));
                fragment.close();
                closed("closed Node argument rejects before send", () -> function.invoke(null, fragment));
            }
            closed("closed fragment getter", fragment::nodeValue);
            Node reacquired = (Node) eval(browser, "ownedFragment");
            check("reacquired node has fresh live wrapper", reacquired != fragment && reacquired.nodeValue() == null);
            try (JsObject fake = (JsObject) eval(browser,
                    "({nodeType:11,nodeName:'#document-fragment',[Symbol.toStringTag]:'DocumentFragment'})")) {
                check("spoofed Node stays JsObject", fake != null);
            }
            browser.navigate(base + "/next").get(15, TimeUnit.SECONDS);
            second.get(15, TimeUnit.SECONDS);
            closed("navigation invalidates fragment", reacquired::nodeValue);
            closed("navigation invalidates JS element", element::textContent);
            check("new document Node bridge", eval(browser, "document") instanceof io.vlinx.webview.dom.Document);
        } finally { server.stop(0); }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
