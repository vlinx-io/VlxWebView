package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.dom.Attribute;
import io.vlinx.webview.dom.Document;
import io.vlinx.webview.dom.Element;
import io.vlinx.webview.dom.Node;
import io.vlinx.webview.dom.NodeType;
import io.vlinx.webview.dom.PointInspection;
import io.vlinx.webview.frame.Frame;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Document, Element and Node content/structure/focus methods and PointInspection on a real page. */
public final class DomNodeAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean iae(Runnable action) {
        try { action.run(); return false; }
        catch (IllegalArgumentException expected) { return true; }
    }

    private static Object eval(Frame frame, String code) throws Exception {
        return frame.executeJavaScriptAsync(code).get(15, TimeUnit.SECONDS);
    }

    private static Element byId(Document d, String id) {
        return d.findElementById(id).orElseThrow();
    }

    private static void document(Frame frame, Document d, Path page) throws Exception {
        check("documentElement is HTML", d.documentElement().orElseThrow().nodeName().equals("HTML"));
        Element made = d.createElement("section");
        check("createElement makes a detached element", made.nodeName().equals("SECTION")
                && made.type() == NodeType.ELEMENT_NODE && Boolean.FALSE.equals(eval(frame, "!!document.querySelector('section')")));
        for (String bad : new String[] {"", " ", "\t"}) {
            check("createElement rejects blank tag length " + bad.length(), iae(() -> d.createElement(bad)));
        }
        Node empty = d.createTextNode();
        check("createTextNode() is an empty text node", empty.type() == NodeType.TEXT_NODE && "".equals(empty.nodeValue()));
        Node text = d.createTextNode("hello");
        check("createTextNode(text) carries the value", text.type() == NodeType.TEXT_NODE && "hello".equals(text.nodeValue())
                && text.nodeName().equals("#text"));
        check("baseUri without <base> is the document URL", d.baseUri().equals(page.toUri().toString()));
        eval(frame, "var b = document.createElement('base'); b.href = 'https://base.example/dir/'; document.head.appendChild(b)");
        check("baseUri follows <base href>", d.baseUri().equals("https://base.example/dir/"));
        eval(frame, "document.querySelector('base').remove()");
        check("node.document() is the owner document", byId(d, "box").document().equals(d)
                || byId(d, "box").document().nodeName().equals("#document"));
        check("document xPath is empty", "".equals(d.xPath()));
        check("element xPath addresses the element", Boolean.TRUE.equals(eval(frame,
                "document.evaluate(" + io.vlinx.webview.Json.stringify(byId(d, "box").xPath())
                        + ", document, null, 9, null).singleNodeValue === document.getElementById('box')")));
    }

    private static void content(Frame frame, Document d) throws Exception {
        Element box = byId(d, "box");
        check("innerHtml()", box.innerHtml().equals("<b>bold</b> text"));
        check("innerHtml(html) replaces content", box.innerHtml("<i id='it'>new</i>")
                && Boolean.TRUE.equals(eval(frame, "!!document.getElementById('it')")));
        check("outerHtml()", box.outerHtml().equals("<div id=\"box\"><i id=\"it\">new</i></div>"));
        check("innerText()", byId(d, "visible").innerText().equals("shown"));
        check("innerText(text) replaces descendants with text", byId(d, "visible").innerText("<b>x</b>")
                && "<b>x</b>".equals(eval(frame, "document.getElementById('visible').textContent"))
                && Boolean.FALSE.equals(eval(frame, "!!document.querySelector('#visible b')")));
        check("innerText of empty element is empty", byId(d, "emptyDiv").innerText().isEmpty());
        check("innerHtml of empty element is empty", byId(d, "emptyDiv").innerHtml().isEmpty());
        Element replaced = byId(d, "replaceMe");
        check("outerHtml(html) replaces the element", replaced.outerHtml("<p id='replacement'>r</p>")
                && Boolean.FALSE.equals(eval(frame, "!!document.getElementById('replaceMe')"))
                && Boolean.TRUE.equals(eval(frame, "!!document.getElementById('replacement')")));

        Element tc = byId(d, "tc");
        check("textContent concatenates descendants, excluding comments", "ab".equals(tc.textContent()));
        check("textContent of document is empty", "".equals(d.textContent()));
        Node commentNode = tc.children().stream().filter(n -> n.type() == NodeType.COMMENT_NODE).findFirst().orElseThrow();
        check("textContent of comment is its value", "note".equals(commentNode.textContent()));
        tc.textContent("plain");
        check("textContent(text) replaces children with one text node", Boolean.TRUE.equals(eval(frame,
                "var t = document.getElementById('tc'); t.childNodes.length === 1 && t.firstChild.nodeType === 3 && t.textContent === 'plain'")));
        Node textChild = tc.children().get(0);
        textChild.nodeValue("edited");
        check("nodeValue(value) on text updates it", "edited".equals(eval(frame, "document.getElementById('tc').textContent")));
        tc.nodeValue("ignored");
        check("nodeValue(value) on element does nothing", "edited".equals(eval(frame, "document.getElementById('tc').textContent")));

        check("nodeName of HTML element is upper case", box.nodeName().equals("DIV"));
        Attribute attr = box.attributes().asNodes().get(0);
        check("nodeName of attribute is its name", attr.nodeName().equals("id"));
        check("type() for element, text, comment, attribute, document",
                box.type() == NodeType.ELEMENT_NODE && textChild.type() == NodeType.TEXT_NODE
                        && commentNode.type() == NodeType.COMMENT_NODE && attr.type() == NodeType.ATTRIBUTE_NODE
                        && d.type() == NodeType.DOCUMENT_NODE);
        check("Attribute.ownerElement is the element", attr.ownerElement().isPresent()
                && attr.ownerElement().get().attributes().get("id").equals("box"));
    }

    private static void structure(Frame frame, Document d) throws Exception {
        Element list = byId(d, "list");
        Element a = byId(d, "a"), c = byId(d, "c");
        Element b = d.createElement("li");
        b.attributes().put("id", "b");
        check("insertChild before a node", list.insertChild(b, c)
                && "a,b,c".equals(eval(frame, "[...document.querySelectorAll('#list li')].map(e => e.id).join()")));
        Element n = d.createElement("li");
        n.attributes().put("id", "n");
        check("appendChild adds at the end", list.appendChild(n)
                && "a,b,c,n".equals(eval(frame, "[...document.querySelectorAll('#list li')].map(e => e.id).join()")));
        check("appendChild moves an existing node", list.appendChild(a)
                && "b,c,n,a".equals(eval(frame, "[...document.querySelectorAll('#list li')].map(e => e.id).join()")));
        Element r = d.createElement("li");
        r.attributes().put("id", "r");
        check("replaceChild swaps the old child", list.replaceChild(r, c)
                && "b,r,n,a".equals(eval(frame, "[...document.querySelectorAll('#list li')].map(e => e.id).join()")));
        check("removeChild detaches", list.removeChild(n)
                && Boolean.FALSE.equals(eval(frame, "!!document.getElementById('n')")));
        check("removed node can be reused", list.appendChild(n)
                && Boolean.TRUE.equals(eval(frame, "!!document.getElementById('n')")));
        check("removeChild of a non-child returns false", !list.removeChild(byId(d, "box")));
        check("insertChild with a non-child reference returns false", !list.insertChild(d.createElement("li"), byId(d, "box")));

        eval(frame, "window.clicks = 0; document.getElementById('btn').addEventListener('click', () => clicks++)");
        byId(d, "btn").click();
        check("click() fires a click event", Double.valueOf(1).equals(((Number) eval(frame, "clicks")).doubleValue()));
    }

    private static void focus(Browser browser, Frame frame, Document d) throws Exception {
        browser.setFocus(true).get(5, TimeUnit.SECONDS);
        Element input = byId(d, "field");
        input.focus();
        check("focus() focuses the element", Boolean.TRUE.equals(eval(frame, "document.activeElement.id === 'field'")));
        check("focusedElement() reports it", d.focusedElement().isPresent()
                && "field".equals(d.focusedElement().get().attributes().get("id")));
        input.blur();
        check("blur() removes focus", Boolean.FALSE.equals(eval(frame, "document.activeElement.id === 'field'")));
        check("focusedElement() empty when nothing is focused", d.focusedElement().isEmpty());
    }

    private static void inspect(Frame frame, Path page) {
        PointInspection onLink = frame.inspect(20, 20);
        check("inspect over a link: node present", onLink.node().isPresent());
        check("inspect over a link: urlElement is the anchor", onLink.urlElement().isPresent()
                && onLink.urlElement().get().nodeName().equals("A"));
        check("inspect over a link: absolute link URL", onLink.absoluteLinkUrl()
                .equals(page.resolveSibling("target.html").toUri().toString()));
        check("inspect over a link: no image URL", onLink.absoluteImageUrl().isEmpty());
        PointInspection onImage = frame.inspect(30, 80);
        check("inspect over an image: absolute image URL", onImage.absoluteImageUrl()
                .equals(page.resolveSibling("pic.png").toUri().toString()));
        check("inspect over an image: no link", onImage.urlElement().isEmpty() && onImage.absoluteLinkUrl().isEmpty());
        PointInspection blank = frame.inspect(300, 250);
        check("inspect over empty area: no link or image", blank.urlElement().isEmpty()
                && blank.absoluteLinkUrl().isEmpty() && blank.absoluteImageUrl().isEmpty());
    }

    public static void main(String[] args) throws Exception {
        Path dir = Files.createDirectories(Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-dom-node"));
        Path page = dir.resolve("page.html");
        Files.write(dir.resolve("pic.png"), java.util.Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAYAAABytg0kAAAAEUlEQVR4nGP4z8DwH4QZYAwAR8oH+WdZbrcAAAAASUVORK5CYII="));
        Files.writeString(page, """
                <!doctype html><meta charset="utf-8"><title>nodes</title>
                <body style="margin:0">
                <a id="lnk" href="target.html" style="position:absolute;left:10px;top:10px;width:100px;height:30px;display:block"><span>link</span></a>
                <img id="pic" src="pic.png" style="position:absolute;left:10px;top:60px;width:50px;height:50px">
                <div style="position:absolute;left:0;top:130px">
                <div id="box"><b>bold</b> text</div>
                <div id="visible">shown</div><div id="emptyDiv"></div>
                <div id="replaceMe">x</div>
                <div id="tc">a<!--note-->b</div>
                <ul id="list"><li id="a"></li><li id="c"></li></ul>
                <button id="btn">b</button><input id="field">
                </div></body>
                """);
        CompletableFuture<Void> loaded = new CompletableFuture<>();
        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url(page.toUri().toString()).size(400, 300)
                .listener(event -> { if (event instanceof BrowserEvent.LoadFinished) loaded.complete(null); })
                .build());
        try {
            loaded.get(30, TimeUnit.SECONDS);
            Frame frame = browser.mainFrame().orElseThrow();
            Document d = frame.document().orElseThrow();
            inspect(frame, page);
            document(frame, d, page);
            content(frame, d);
            structure(frame, d);
            focus(browser, frame, d);
        } finally {
            browser.close();
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
