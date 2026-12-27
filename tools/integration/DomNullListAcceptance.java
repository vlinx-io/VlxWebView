package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.dom.Document;
import io.vlinx.webview.dom.Element;
import io.vlinx.webview.dom.FormElement;
import io.vlinx.webview.dom.NodeType;
import io.vlinx.webview.dom.SelectElement;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** Known node values and immutable public DOM results on an owned real renderer page. */
public final class DomNullListAcceptance {
    private static int checks;
    private static void check(String name, boolean ok) {
        if (!ok) throw new AssertionError(name);
        checks++; System.out.println("PASS " + name);
    }
    private static void immutable(String name, Runnable action) {
        try { action.run(); throw new AssertionError(name); }
        catch (UnsupportedOperationException expected) { check(name, true); }
    }
    private static void list(String name, Supplier<? extends List<?>> query, boolean empty) {
        List<?> snapshot = query.get(); int count = snapshot.size();
        check(name + " expected presence", snapshot.isEmpty() == empty);
        immutable(name + " add", () -> snapshot.add(null));
        immutable(name + " remove", () -> snapshot.remove(empty ? null : snapshot.get(0)));
        immutable(name + " clear", snapshot::clear);
        check(name + " fresh query unchanged", query.get().size() == count);
    }
    public static void main(String[] args) throws Exception {
        Path work = Path.of(args[1]); Files.createDirectory(work);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] body = ("<!doctype html><title>owned DOM values</title>"
                    + "<div id='list'><span id='same' class='hit'>text</span><span id='same' class='hit'>more</span></div>"
                    + "<div id='empty'></div><form id='form'><input name='owned'><select id='select'>"
                    + "<option>a</option><option>b</option></select></form><form id='emptyForm'></form>"
                    + "<select id='emptySelect'></select>").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/html; charset=UTF-8");
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) { output.write(body); }
        });
        server.start(); CompletableFuture<Void> loaded = new CompletableFuture<>();
        try (Browser browser = Browser.launch(BrowserOptions.builder().hostExecutable(Path.of(args[0]))
                .runtimeDirectory(work.resolve("runtime")).instanceId("dom").size(128, 128)
                .url("http://127.0.0.1:" + server.getAddress().getPort() + "/")
                .listener(event -> { if (event instanceof BrowserEvent.LoadFinished) loaded.complete(null); }).build())) {
            loaded.get(15, TimeUnit.SECONDS);
            Document doc = browser.mainFrame().orElseThrow().document().orElseThrow();
            Element root = doc.documentElement().orElseThrow();
            check("document nodeValue null", doc.nodeValue() == null);
            check("element nodeValue null", root.nodeValue() == null);
            check("document type nodeValue null", doc.children().stream()
                    .filter(node -> node.type() == NodeType.DOCUMENT_TYPE_NODE).findFirst().orElseThrow().nodeValue() == null);
            check("empty text nodeValue stays empty", doc.createTextNode("").nodeValue().equals(""));
            check("nonempty text nodeValue preserved", doc.createTextNode("owned text").nodeValue().equals("owned text"));
            Element nonempty = doc.findElementById("list").orElseThrow();
            Element empty = doc.findElementById("empty").orElseThrow();
            list("children nonempty", nonempty::children, false); list("children empty", empty::children, true);
            list("id nonempty", () -> doc.findElementsById("same"), false); list("id empty", () -> doc.findElementsById("missing"), true);
            list("name nonempty", () -> doc.findElementsByName("owned"), false); list("name empty", () -> doc.findElementsByName("missing"), true);
            list("tag nonempty", () -> doc.findElementsByTagName("span"), false); list("tag empty", () -> doc.findElementsByTagName("missing"), true);
            list("class nonempty", () -> doc.findElementsByClassName("hit"), false); list("class empty", () -> doc.findElementsByClassName("missing"), true);
            list("css nonempty", () -> doc.findElementsByCssSelector("#list span"), false); list("css empty", () -> doc.findElementsByCssSelector(".missing"), true);
            FormElement form = (FormElement) doc.findElementById("form").orElseThrow();
            FormElement emptyForm = (FormElement) doc.findElementById("emptyForm").orElseThrow();
            list("form controls nonempty", form::controls, false); list("form controls empty", emptyForm::controls, true);
            SelectElement select = (SelectElement) doc.findElementById("select").orElseThrow();
            SelectElement emptySelect = (SelectElement) doc.findElementById("emptySelect").orElseThrow();
            list("select options nonempty", select::options, false); list("select options empty", emptySelect::options, true);
        } finally { server.stop(0); }
        System.out.println("RESULT " + checks + "/0");
    }
}
