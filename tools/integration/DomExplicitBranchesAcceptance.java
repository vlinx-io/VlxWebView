package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.ObjectClosedException;
import io.vlinx.webview.dom.Document;
import io.vlinx.webview.dom.Element;
import io.vlinx.webview.dom.FormElement;
import io.vlinx.webview.dom.InputElement;
import io.vlinx.webview.dom.Node;
import io.vlinx.webview.dom.NodeType;
import io.vlinx.webview.dom.SelectElement;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** Explicit closed-node/search/value branches missing from the prior 85/40 checks. */
public final class DomExplicitBranchesAcceptance {
    private static int checks;

    private static void check(String label, boolean condition) {
        if (!condition) throw new AssertionError(label);
        checks++;
        System.out.println("PASS " + label);
    }

    private static void rejects(String label, Class<? extends RuntimeException> type, Runnable action) {
        try { action.run(); }
        catch (RuntimeException exception) {
            if (!type.isInstance(exception)) throw exception;
            check(label, true);
            return;
        }
        throw new AssertionError(label);
    }

    private static void closed(String label, Element element, Consumer<Element> action) {
        element.close();
        rejects(label, ObjectClosedException.class, () -> action.accept(element));
    }

    private static Node byType(Node node, NodeType type) {
        for (Node child : node.children()) {
            if (child.type() == type) return child;
        }
        throw new AssertionError("Missing actual " + type);
    }

    public static void main(String[] args) throws Exception {
        Path work = Path.of(args[1]);
        Files.createDirectory(work);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] body = ("<!doctype html><title>owned explicit DOM branches</title>"
                    + "<div id='node' data-owned='attribute payload'><!--comment payload--></div>"
                    + "<form id='form'><input id='input' type='checkbox'><select id='select'>"
                    + "<option>one</option></select></form>").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/html; charset=UTF-8");
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) { output.write(body); }
        });
        server.createContext("/owned.xml", exchange -> {
            byte[] body = ("<?xml version='1.0'?><?xml-stylesheet type='text/css' href='/owned.css'?>"
                    + "<?owned processing payload?>"
                    + "<owned><![CDATA[cdata payload]]><!--xml comment payload--></owned>")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/xml; charset=UTF-8");
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) { output.write(body); }
        });
        server.createContext("/owned.css", exchange -> {
            byte[] body = "owned { display: block; white-space: pre; }".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/css; charset=UTF-8");
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) { output.write(body); }
        });
        server.start();
        CompletableFuture<Void> htmlLoaded = new CompletableFuture<>();
        CompletableFuture<Void> xmlLoaded = new CompletableFuture<>();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        try (Browser browser = Browser.launch(BrowserOptions.builder().hostExecutable(Path.of(args[0]))
                .runtimeDirectory(work.resolve("runtime")).instanceId("explicit-dom").size(128, 128)
                .url(base + "/").listener(event -> {
                    if (event instanceof BrowserEvent.LoadFinished finished) {
                        htmlLoaded.complete(null);
                        if (finished.url().equals(base + "/owned.xml")) xmlLoaded.complete(null);
                    }
                }).build())) {
            htmlLoaded.get(15, TimeUnit.SECONDS);
            Document doc = browser.mainFrame().orElseThrow().document().orElseThrow();
            Element node = doc.findElementById("node").orElseThrow();
            check("attribute nodeValue", node.attributeNodes().stream()
                    .filter(attribute -> attribute.nodeName().equals("data-owned")).findFirst().orElseThrow()
                    .nodeValue().equals("attribute payload"));
            check("comment nodeValue", byType(node, NodeType.COMMENT_NODE).nodeValue().equals("comment payload"));
            rejects("id empty", IllegalArgumentException.class, () -> node.findElementsById(""));
            rejects("name empty", IllegalArgumentException.class, () -> node.findElementsByName(""));
            rejects("tag empty", IllegalArgumentException.class, () -> node.findElementsByTagName(""));
            rejects("class empty", IllegalArgumentException.class, () -> node.findElementsByClassName(""));
            rejects("css empty", IllegalArgumentException.class, () -> node.findElementsByCssSelector(""));

            closed("closed nodeValue", doc.findElementById("node").orElseThrow(), Element::nodeValue);
            closed("closed children", doc.findElementById("node").orElseThrow(), Element::children);
            closed("closed id search", doc.findElementById("node").orElseThrow(), n -> n.findElementsById("owned"));
            closed("closed name search", doc.findElementById("node").orElseThrow(), n -> n.findElementsByName("owned"));
            closed("closed tag search", doc.findElementById("node").orElseThrow(), n -> n.findElementsByTagName("span"));
            closed("closed class search", doc.findElementById("node").orElseThrow(), n -> n.findElementsByClassName("owned"));
            closed("closed css search", doc.findElementById("node").orElseThrow(), n -> n.findElementsByCssSelector("span"));
            closed("closed form controls", doc.findElementById("form").orElseThrow(), n -> ((FormElement) n).controls());
            closed("closed select options", doc.findElementById("select").orElseThrow(), n -> ((SelectElement) n).options());
            closed("closed isTextField", doc.findElementById("input").orElseThrow(), n -> ((InputElement) n).isTextField());
            closed("closed isChecked", doc.findElementById("input").orElseThrow(), n -> ((InputElement) n).isChecked());
            closed("closed check", doc.findElementById("input").orElseThrow(), n -> ((InputElement) n).check());
            closed("closed uncheck", doc.findElementById("input").orElseThrow(), n -> ((InputElement) n).uncheck());

            browser.navigateAndWait(base + "/owned.xml").get(10, TimeUnit.SECONDS);
            xmlLoaded.get(15, TimeUnit.SECONDS);
            Document xml = browser.mainFrame().orElseThrow().document().orElseThrow();
            check("processing instruction nodeValue", xml.children().stream()
                    .filter(n -> n.type() == NodeType.PROCESSING_INSTRUCTIONS_NODE && n.nodeName().equals("owned"))
                    .findFirst().orElseThrow().nodeValue().equals("processing payload"));
            Element xmlRoot = xml.documentElement().orElseThrow();
            check("CDATA nodeValue", byType(xmlRoot, NodeType.C_DATA_SECTION_NODE).nodeValue().equals("cdata payload"));
            check("XML comment nodeValue", byType(xmlRoot, NodeType.COMMENT_NODE).nodeValue().equals("xml comment payload"));
        } finally { server.stop(0); }
        System.out.println("RESULT " + checks + "/0");
    }
}
