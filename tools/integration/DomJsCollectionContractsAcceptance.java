package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.ObjectClosedException;
import io.vlinx.webview.dom.Document;
import io.vlinx.webview.dom.FormElement;
import io.vlinx.webview.dom.Node;
import io.vlinx.webview.dom.NodeType;
import io.vlinx.webview.dom.XPathException;
import io.vlinx.webview.dom.XPathResult;
import io.vlinx.webview.dom.XPathResultType;
import io.vlinx.webview.js.JsArray;
import io.vlinx.webview.js.JsObject;
import io.vlinx.webview.js.JsPromise;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Public DOM and JS collection entry points against one owned, real page. */
public final class DomJsCollectionContractsAcceptance {
    private static int checks;

    private static void check(String label, boolean condition) {
        if (!condition) throw new AssertionError(label);
        checks++;
        System.out.println("PASS " + label);
    }

    private static void fails(String label, Class<? extends Throwable> type, Runnable action) {
        try { action.run(); }
        catch (Throwable error) {
            if (!type.isInstance(error)) throw new AssertionError(label, error);
            check(label, true);
            return;
        }
        throw new AssertionError(label + " did not throw " + type.getSimpleName());
    }

    private static Object eval(Browser browser, String script) throws Exception {
        return browser.mainFrame().orElseThrow().executeJavaScriptAsync(script).get(15, TimeUnit.SECONDS);
    }

    private static void queries(XPathResult result, XPathResultType type, String label) {
        check(label + " type", result.type() == type);
        check(label + " number predicate", result.isNumber() == (type == XPathResultType.NUMBER));
        check(label + " string predicate", result.isString() == (type == XPathResultType.STRING));
        check(label + " boolean predicate", result.isBoolean() == (type == XPathResultType.BOOLEAN));
        check(label + " single predicate", result.isSingleNode() ==
                (type == XPathResultType.ANY_UNORDERED_NODE || type == XPathResultType.FIRST_ORDERED_NODE));
        check(label + " iterator predicate", result.isIterator() ==
                (type == XPathResultType.UNORDERED_NODE_ITERATOR || type == XPathResultType.ORDERED_NODE_ITERATOR));
        check(label + " snapshot predicate", result.isSnapshotNodes() ==
                (type == XPathResultType.UNORDERED_NODE_SNAPSHOT || type == XPathResultType.ORDERED_NODE_SNAPSHOT));
    }

    private static XPathResult[] values(Document document) {
        return new XPathResult[] {
                document.evaluate("count(//*[@id='tree']/span)", XPathResultType.NUMBER),
                document.evaluate("string(//*[@id='left'])", XPathResultType.STRING),
                document.evaluate("true()", XPathResultType.BOOLEAN),
                document.evaluate("//*[@id='left']", XPathResultType.FIRST_ORDERED_NODE),
                document.evaluate("//*[@id='tree']/span", XPathResultType.ORDERED_NODE_ITERATOR),
                document.evaluate("//*[@id='tree']/span", XPathResultType.ORDERED_NODE_SNAPSHOT)
        };
    }

    private static void closedValues(XPathResult[] values, String label) {
        fails(label + " number", ObjectClosedException.class, values[0]::asNumber);
        fails(label + " string", ObjectClosedException.class, values[1]::asString);
        fails(label + " boolean", ObjectClosedException.class, values[2]::asBoolean);
        fails(label + " single", ObjectClosedException.class, values[3]::asSingleNode);
        fails(label + " iterator", ObjectClosedException.class, values[4]::iterateNext);
        fails(label + " snapshot", ObjectClosedException.class, values[5]::asSnapshotNodes);
    }

    public static void main(String[] args) throws Exception {
        Path work = Path.of(args[1]);
        Files.createDirectory(work);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] html = ("<!doctype html><title>owned A7 contracts</title>"
                    + "<div id='tree'>before<span id='left'>L</span><!--middle--><span id='right'>R</span></div>"
                    + "<p id='evalOwner'>owned</p><form id='missing'></form>"
                    + "<form id='empty' action='' method=''></form>"
                    + "<form id='relative' action='../submit?x=1' method='PoSt'></form>")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/html; charset=UTF-8");
            exchange.sendResponseHeaders(200, html.length);
            try (var stream = exchange.getResponseBody()) { stream.write(html); }
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        CompletableFuture<Void> first = new CompletableFuture<>();
        CompletableFuture<Void> next = new CompletableFuture<>();
        try (Browser browser = Browser.launch(BrowserOptions.builder().hostExecutable(Path.of(args[0]))
                .runtimeDirectory(work.resolve("runtime")).instanceId("dom-js-collections").size(128, 128)
                .url(base + "/").listener(event -> {
                    if (event instanceof BrowserEvent.LoadFinished finished) {
                        first.complete(null);
                        if (finished.url().endsWith("/next")) next.complete(null);
                    }
                }).build())) {
            first.get(15, TimeUnit.SECONDS);
            Document document = browser.mainFrame().orElseThrow().document().orElseThrow();
            Node tree = document.findElementById("tree").orElseThrow();
            Node left = document.findElementById("left").orElseThrow();
            Node right = document.findElementById("right").orElseThrow();
            Node text = left.previousSibling().orElseThrow();
            Node comment = left.nextSibling().orElseThrow();
            check("document parent empty", document.parent().isEmpty());
            check("element actual parent identity", left.parent().orElseThrow() == tree);
            check("previous sibling includes text", text.type() == NodeType.TEXT_NODE
                    && text.nodeValue().equals("before"));
            check("next sibling includes comment", comment.type() == NodeType.COMMENT_NODE
                    && comment.nodeValue().equals("middle"));
            check("text next sibling identity", text.nextSibling().orElseThrow() == left);
            check("comment previous sibling identity", comment.previousSibling().orElseThrow() == left);
            check("comment next sibling identity", comment.nextSibling().orElseThrow() == right);
            check("first previous sibling empty", text.previousSibling().isEmpty());
            check("last next sibling empty", right.nextSibling().isEmpty());
            Node detached = (Node) eval(browser, "document.createElement('aside')");
            check("detached parent empty", detached.parent().isEmpty());
            check("detached previous sibling empty", detached.previousSibling().isEmpty());
            check("detached next sibling empty", detached.nextSibling().isEmpty());
            Node fragment = (Node) eval(browser,
                    "window.fragment = document.createDocumentFragment(); fragment.append(document.createTextNode('F')); fragment");
            check("fragment parent empty", fragment.parent().isEmpty());
            check("fragment child parent identity", fragment.children().get(0).parent().orElseThrow() == fragment);
            detached.close();
            fails("closed parent", ObjectClosedException.class, detached::parent);
            fails("closed previous sibling", ObjectClosedException.class, detached::previousSibling);
            fails("closed next sibling", ObjectClosedException.class, detached::nextSibling);

            FormElement missing = (FormElement) document.findElementById("missing").orElseThrow();
            FormElement empty = (FormElement) document.findElementById("empty").orElseThrow();
            FormElement relative = (FormElement) document.findElementById("relative").orElseThrow();
            check("missing action attribute empty", missing.action().isEmpty());
            check("missing method attribute empty", missing.method().isEmpty());
            check("explicit empty action", empty.action().isEmpty());
            check("explicit empty method", empty.method().isEmpty());
            check("relative action remains raw", relative.action().equals("../submit?x=1"));
            check("method case remains raw", relative.method().equals("PoSt"));
            relative.putAttribute("action", "./changed path");
            relative.putAttribute("method", "CuStOm");
            check("action mutation reads raw", relative.action().equals("./changed path"));
            check("method mutation reads raw", relative.method().equals("CuStOm"));
            relative.removeAttribute("action");
            relative.removeAttribute("method");
            check("removed action empty", relative.action().isEmpty());
            check("removed method empty", relative.method().isEmpty());
            relative.close();
            fails("closed form action", ObjectClosedException.class, relative::action);
            fails("closed form method", ObjectClosedException.class, relative::method);

            for (XPathResultType type : XPathResultType.values()) {
                if (type == XPathResultType.ANY || type == XPathResultType.UNRECOGNIZED) continue;
                String expression = switch (type) {
                    case NUMBER -> "count(//*[@id='tree']/span)";
                    case STRING -> "string(//*[@id='left'])";
                    case BOOLEAN -> "true()";
                    default -> "//*[@id='tree']/span";
                };
                queries(document.evaluate(expression, type), type, "XPath " + type);
            }
            XPathResult[] values = values(document);
            check("XPath numeric value", values[0].asNumber() == 2);
            check("XPath string value", values[1].asString().equals("L"));
            check("XPath boolean true", values[2].asBoolean());
            check("XPath boolean false", !document.evaluate("false()", XPathResultType.BOOLEAN).asBoolean());
            check("XPath ANY actual numeric type", document.evaluate("count(//span)").type() == XPathResultType.NUMBER);
            check("XPath single actual Node", values[3].asSingleNode().orElseThrow() == left);
            check("XPath empty single", document.evaluate("//*[@id='absent']", XPathResultType.FIRST_ORDERED_NODE)
                    .asSingleNode().isEmpty());
            check("XPath iterator first", values[4].iterateNext().orElseThrow() == left);
            check("XPath iterator second", values[4].iterateNext().orElseThrow() == right);
            check("XPath iterator end empty", values[4].iterateNext().isEmpty());
            List<Node> snapshot = values[5].asSnapshotNodes();
            check("XPath snapshot order", snapshot.equals(List.of(left, right)));
            fails("XPath snapshot immutable", UnsupportedOperationException.class, snapshot::clear);
            fails("wrong number getter", XPathException.class, values[1]::asNumber);
            fails("wrong string getter", XPathException.class, values[0]::asString);
            fails("wrong boolean getter", XPathException.class, values[0]::asBoolean);
            fails("wrong single getter", XPathException.class, values[0]::asSingleNode);
            fails("wrong iterator getter", XPathException.class, values[0]::iterateNext);
            fails("wrong snapshot getter", XPathException.class, values[0]::asSnapshotNodes);
            Node ordinary = document.findElementById("evalOwner").orElseThrow();
            XPathResult ordinaryResult = ordinary.evaluate("string(.)", XPathResultType.STRING);
            ordinary.close();
            check("ordinary Node close keeps owning document result", ordinaryResult.asString().equals("owned"));

            JsArray array = (JsArray) eval(browser, "window.arraySnapshot = [1, 1.25, null, undefined, 'text', true,"
                    + "[2,null], document.getElementById('left'), new Uint8Array([0,127,255]).buffer,"
                    + "({key:'raw'}), Promise.resolve(9), new Set([1,null,document.getElementById('left')]),"
                    + "new Map([['node',document.getElementById('left')],['nested',[3]]])]; arraySnapshot");
            List<Object> mapped = array.toList();
            check("array Number maps Double", mapped.get(0) instanceof Double && mapped.get(0).equals(1.0));
            check("array fractional Number preserved", mapped.get(1).equals(1.25));
            check("array null and undefined preserved", mapped.get(2) == null && mapped.get(3) == null);
            check("array string and boolean preserved", mapped.get(4).equals("text") && mapped.get(5).equals(true));
            List<?> nested = (List<?>) mapped.get(6);
            check("nested array maps List", nested.size() == 2 && nested.get(0).equals(2.0) && nested.get(1) == null);
            fails("nested array immutable", UnsupportedOperationException.class, nested::clear);
            check("array real Node preserves owner identity", mapped.get(7) == left);
            check("array ArrayBuffer maps bytes", Arrays.equals((byte[]) mapped.get(8), new byte[]{0,127,(byte)255}));
            check("array Object maps JsObject", mapped.get(9) instanceof JsObject object
                    && object.property("key").orElseThrow().equals("raw"));
            check("array Promise maps JsPromise", mapped.get(10) instanceof JsPromise);
            Set<?> set = (Set<?>) mapped.get(11);
            check("array Set maps live elements", set.size() == 3 && set.contains(1.0) && set.contains(null) && set.contains(left));
            fails("converted Set immutable", UnsupportedOperationException.class, set::clear);
            Map<?,?> map = (Map<?,?>) mapped.get(12);
            check("array Map retains real Node", map.get("node") == left);
            check("array Map converts nested array", map.get("nested").equals(List.of(3.0)));
            fails("converted Map immutable", UnsupportedOperationException.class, map::clear);
            fails("converted array immutable", UnsupportedOperationException.class, mapped::clear);
            eval(browser, "arraySnapshot[11].add('late'); arraySnapshot[12].set('late',4); null");
            List<Object> refreshed = array.toList();
            check("Set conversion re-reads current values", ((Set<?>) refreshed.get(11)).contains("late") && !set.contains("late"));
            check("Map conversion re-reads current values", ((Map<?,?>) refreshed.get(12)).get("late").equals(4.0)
                    && !map.containsKey("late"));
            try (JsArray numeric = (JsArray) eval(browser, "[1,2.25,null,undefined]")) {
                check("typed Double conversion", numeric.toList(Double.class).equals(Arrays.asList(1.0,2.25,null,null)));
                check("typed Number accepts Double", numeric.toList(Number.class).get(0) instanceof Double);
                fails("typed Number does not truncate to Integer", IllegalArgumentException.class,
                        () -> numeric.toList(Integer.class));
                fails("typed Number does not stringify", IllegalArgumentException.class,
                        () -> numeric.toList(String.class));
                fails("typed list immutable", UnsupportedOperationException.class, () -> numeric.toList(Double.class).clear());
            }
            try (JsArray nodes = (JsArray) eval(browser, "[document.getElementById('left'),null]")) {
                check("typed Node conversion", nodes.toList(Node.class).get(0) == left && nodes.toList(Node.class).get(1) == null);
            }
            try (JsArray recursive = (JsArray) eval(browser, "window.recursive=[]; recursive.push(recursive); recursive")) {
                List<Object> list = recursive.toList();
                check("nested array identity terminates recursive conversion", list.get(0) == list);
            }
            JsArray disposed = (JsArray) eval(browser, "[1]");
            disposed.close();
            fails("disposed untyped array", ObjectClosedException.class, disposed::toList);
            fails("disposed typed array", ObjectClosedException.class, () -> disposed.toList(Double.class));

            document.close();
            closedValues(values, "document close blocks XPath");
            queries(values[0], XPathResultType.NUMBER, "closed XPath queries");
            Document reacquired = browser.mainFrame().orElseThrow().document().orElseThrow();
            check("reacquired document independent of closed wrapper", reacquired != document && !reacquired.isClosed());
            XPathResult[] navigationValues = values(reacquired);
            browser.navigate(base + "/next").get(15, TimeUnit.SECONDS);
            next.get(15, TimeUnit.SECONDS);
            closedValues(navigationValues, "navigation invalidates XPath document");
            fails("navigation invalidates untyped array", ObjectClosedException.class, array::toList);
            fails("navigation invalidates typed array", ObjectClosedException.class, () -> array.toList(Object.class));
            check("new document XPath independently usable", browser.mainFrame().orElseThrow().document().orElseThrow()
                    .evaluate("count(//span)", XPathResultType.NUMBER).asNumber() == 2);
        } finally { server.stop(0); }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
