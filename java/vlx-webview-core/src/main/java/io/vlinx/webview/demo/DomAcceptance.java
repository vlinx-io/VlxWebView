package io.vlinx.webview.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.NativeKeyCodes;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.ObjectClosedException;
import io.vlinx.webview.dom.Document;
import io.vlinx.webview.dom.DocumentPosition;
import io.vlinx.webview.dom.Element;
import io.vlinx.webview.dom.Node;
import io.vlinx.webview.dom.FormElement;
import io.vlinx.webview.dom.FrameElement;
import io.vlinx.webview.dom.ImageElement;
import io.vlinx.webview.dom.InputElement;
import io.vlinx.webview.dom.NodeType;
import io.vlinx.webview.dom.OptionElement;
import io.vlinx.webview.dom.SelectElement;
import io.vlinx.webview.dom.TextAreaElement;
import io.vlinx.webview.dom.event.CustomEvent;
import io.vlinx.webview.dom.event.CustomEventParams;
import io.vlinx.webview.dom.event.Event;
import io.vlinx.webview.dom.event.EventParams;
import io.vlinx.webview.dom.event.KeyEventParams;
import io.vlinx.webview.dom.event.MouseEventParams;
import io.vlinx.webview.dom.event.TouchEvent;
import io.vlinx.webview.dom.event.TouchEventParams;
import io.vlinx.webview.dom.event.UiEventModifierParams;
import io.vlinx.webview.dom.event.WheelEvent;
import io.vlinx.webview.dom.event.WheelEventParams;
import io.vlinx.webview.ui.KeyModifiers;
import io.vlinx.webview.ui.Point;
import io.vlinx.webview.ui.TouchPoint;
import io.vlinx.webview.ui.event.MouseEntered;
import io.vlinx.webview.ui.event.MouseExited;
import io.vlinx.webview.ui.event.TouchCanceled;
import io.vlinx.webview.ui.event.TouchEnded;
import io.vlinx.webview.ui.event.TouchMoved;
import io.vlinx.webview.ui.event.TouchStarted;
import io.vlinx.webview.dom.event.EventOptions;
import io.vlinx.webview.dom.event.EventPhase;
import io.vlinx.webview.dom.event.EventType;
import io.vlinx.webview.dom.event.KeyEvent;
import io.vlinx.webview.dom.event.MouseEvent;
import io.vlinx.webview.event.Observer;
import io.vlinx.webview.KeyEventKind;
import io.vlinx.webview.MouseButton;
import io.vlinx.webview.dom.XPathResult;
import io.vlinx.webview.dom.XPathResultType;
import io.vlinx.webview.frame.EditorCommand;
import io.vlinx.webview.frame.Frame;
import io.vlinx.webview.dom.PointInspection;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Cross-process DOM service acceptance suite covering tree traversal, attributes, queries,
 * HTML/text mutations, structural operations, forms, DOM events, synthetic event dispatch,
 * injected touch/hover input, frame hierarchy, editor commands, point inspection, handle
 * identity/closure, navigation invalidation, and live-site traversal.
 *
 * <pre>
 * java -cp target/classes -Dvlxwebview.host=&lt;path-to-vlxhost&gt; \
 *      io.vlinx.webview.demo.DomAcceptance
 * </pre>
 *
 * <p>Runs headlessly without opening a window. Exits with code 0 when all checks pass, or code 1
 * if any check fails.
 */
public final class DomAcceptance {

    private static final Path WORK_DIR =
            Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-dom-acceptance");
    private static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        Path host = BrowserOptions.defaultHostExecutable();
        if (host == null) {
            System.err.println("Host executable not found; specify via -Dvlxwebview.host=<path>");
            System.exit(2);
        }
        Files.createDirectories(WORK_DIR);
        Path page = writePage();

        CompletableFuture<Void> loaded = new CompletableFuture<>();
        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(host)
                .url(page.toUri().toString())
                .size(1024, 768)
                // Pass -Dvlxwebview.hostLog=true to inherit native host output for diagnostics.
                .inheritHostOutput(Boolean.getBoolean("vlxwebview.hostLog"))
                .listener(event -> {
                    if (event instanceof BrowserEvent.LoadFinished) {
                        loaded.complete(null);
                    }
                })
                .build());
        try {
            loaded.get(30, TimeUnit.SECONDS);
            Frame frame = browser.mainFrame().orElseThrow();

            checkTree(browser, frame);
            checkAttributes(browser, frame);
            checkFind(browser, frame);
            checkContent(browser, frame);
            checkStructure(browser, frame, page);
            checkForms(browser, frame);
            checkEvents(browser, frame);
            checkDispatch(browser, frame);
            checkInjectedTouchAndHover(browser, frame);
            checkFrameTreeAndCommands(browser, frame);
            checkIdentityAndClose(browser, frame);
            checkInvalidationOnNavigation(browser, frame, page);
            checkRealSite(browser, frame);
        } finally {
            browser.close();
        }

        System.out.println();
        if (failures.isEmpty()) {
            System.out.println("All DOM acceptance checks passed");
            System.exit(0);
        }
        System.out.println(failures.size() + " check(s) failed:");
        failures.forEach(item -> System.out.println("  - " + item));
        System.exit(1);
    }

    /** 1. Full DOM tree traversal matches the element count reported by the page itself. */
    private static void checkTree(Browser browser, Frame frame) throws Exception {
        System.out.println("\n1. Tree traversal");

        Document document = frame.document().orElseThrow();
        report("Obtained document with nodeName " + document.nodeName(),
                document.type() == NodeType.DOCUMENT_NODE && "#document".equals(document.nodeName()));

        Element root = document.documentElement().orElseThrow();
        report("Root element is " + root.nodeName(), "HTML".equals(root.nodeName()));

        long started = System.nanoTime();
        List<Node> all = new ArrayList<>();
        walk(root, all);
        long millis = (System.nanoTime() - started) / 1_000_000;

        long elements = all.stream().filter(node -> node.type() == NodeType.ELEMENT_NODE).count();
        Object expected = browser.executeJavaScript("document.querySelectorAll('*').length")
                .get(10, TimeUnit.SECONDS);
        report("Traversed " + elements + " elements, page counted " + expected
                        + " (" + all.size() + " total nodes including text/comments in " + millis + " ms)",
                expected instanceof Number number && number.intValue() == elements);

        // Verify sibling and parent consistency.
        Element list = document.documentElement().orElseThrow();
        Node body = findByName(list, "BODY");
        List<Node> children = body.children();
        Node first = children.get(0);
        report("First child of body has no previousSibling", first.previousSibling().isEmpty());
        Node second = first.nextSibling().orElseThrow();
        report("Stepping nextSibling -> previousSibling returns the same node",
                second.previousSibling().orElseThrow() == first);
        report("Child's parent is body", first.parent().orElseThrow() == body);
        report("Node's owning document is the same Document instance", first.document() == document);

        // Verify distinct node types are recognized.
        boolean sawText = all.stream().anyMatch(node -> node.type() == NodeType.TEXT_NODE);
        boolean sawComment = all.stream().anyMatch(node -> node.type() == NodeType.COMMENT_NODE);
        report("Both TEXT_NODE and COMMENT_NODE are recognized", sawText && sawComment);

        Node comment = all.stream()
                .filter(node -> node.type() == NodeType.COMMENT_NODE).findFirst().orElseThrow();
        report("Comment nodeValue is \"" + comment.nodeValue() + "\"",
                "This is a comment".equals(comment.nodeValue()));

        Element target = document.documentElement().orElseThrow();
        Node article = findByName(target, "ARTICLE");
        Set<DocumentPosition> position = article.compareDocumentPosition(body);
        report("Position of body relative to article is " + position,
                position.contains(DocumentPosition.CONTAINS)
                        && position.contains(DocumentPosition.PRECEDING));

        String xPath = article.xPath();
        Object sameNode = browser.executeJavaScript(
                        "document.evaluate(" + quote(xPath) + ", document, null, 9, null)"
                                + ".singleNodeValue === document.querySelector('article')")
                .get(10, TimeUnit.SECONDS);
        report("article xPath is " + xPath + " and resolves back to the same element",
                Boolean.TRUE.equals(sameNode));
    }

    /** 2. Attribute read, write, and removal verified via JavaScript readback. */
    private static void checkAttributes(Browser browser, Frame frame) throws Exception {
        System.out.println("\n2. Attribute operations");

        Document document = frame.document().orElseThrow();
        Element article = (Element) findByName(document.documentElement().orElseThrow(), "ARTICLE");

        report("Read id -> " + article.attributeValue("id"), "main".equals(article.attributeValue("id")));
        report("Reading nonexistent attribute returns empty string rather than null",
                "".equals(article.attributeValue("nonexistent-attr")));
        report("hasAttribute distinguishes missing attributes from empty-string attributes",
                article.hasAttribute("data-empty") && !article.hasAttribute("data-missing"));

        Map<String, String> attributes = article.attributes().asMap();
        report("Read all 3 attributes via attributes().asMap()",
                attributes.size() == 3 && "main".equals(attributes.get("id"))
                        && "".equals(attributes.get("data-empty")));

        report("Attribute nodes are accessible, first is " + article.attributeNodes().get(0).nodeName(),
                article.attributeNodes().size() == 3
                        && article.attributeNodes().get(0).type() == NodeType.ATTRIBUTE_NODE);
        report("Attribute node's ownerElement points back to article",
                article.attributeNodes().get(0).ownerElement().orElseThrow() == article);

        // Intentional UTF-8 multi-byte attribute name and value round-trip test.
        article.putAttribute("data-\u5199\u5165\u7684", "\u503c\u4e5f\u662f\u4e2d\u6587");
        Object readBack = browser.executeJavaScript(
                "document.querySelector('article').getAttribute('data-\u5199\u5165\u7684')")
                .get(10, TimeUnit.SECONDS);
        report("UTF-8 attribute written via putAttribute matches JavaScript readback",
                "\u503c\u4e5f\u662f\u4e2d\u6587".equals(readBack));

        article.removeAttribute("data-\u5199\u5165\u7684");
        Object afterRemove = browser.executeJavaScript(
                "document.querySelector('article').hasAttribute('data-\u5199\u5165\u7684')")
                .get(10, TimeUnit.SECONDS);
        report("Attribute is absent in page after removeAttribute", Boolean.FALSE.equals(afterRemove));

        Node paragraph = findByName(document.documentElement().orElseThrow(), "P");
        paragraph.textContent("Updated paragraph");
        Object text = browser.executeJavaScript("document.querySelector('p').textContent")
                .get(10, TimeUnit.SECONDS);
        report("Page textContent after update is \"" + text + "\"", "Updated paragraph".equals(text));
        report("Reading textContent back via DOM matches update",
                "Updated paragraph".equals(paragraph.textContent()));
    }

    /** 3. Element lookup by ID, name, tag, class, CSS selector, and XPath. */
    private static void checkFind(Browser browser, Frame frame) throws Exception {
        System.out.println("\n3. Element lookup and XPath");

        Document document = frame.document().orElseThrow();

        Element byId = document.findElementById("main").orElseThrow();
        report("findElementById found " + byId.nodeName(), "ARTICLE".equals(byId.nodeName()));
        report("findElementById for missing ID returns empty Optional",
                document.findElementById("no-such-id").isEmpty());
        report("findElementsById returns 1 element", document.findElementsById("main").size() == 1);

        Element byName = document.findElementByName("\u5173\u952e\u5b57").orElseThrow();
        report("findElementByName found " + byName.nodeName() + " with type "
                        + byName.attributeValue("type"),
                "INPUT".equals(byName.nodeName()) && "text".equals(byName.attributeValue("type")));

        List<Element> byTag = document.findElementsByTagName("li");
        report("findElementsByTagName found " + byTag.size() + " li elements", byTag.size() == 3);
        report("findElementByTagName returns the first li element",
                "\u7532".equals(document.findElementByTagName("li").orElseThrow().textContent()));

        List<Element> byClass = document.findElementsByClassName("\u9879");
        report("findElementsByClassName found " + byClass.size() + " elements", byClass.size() == 3);

        // Compound CSS selector: second li under direct child ul of article.
        long started = System.nanoTime();
        Element css = document.findElementByCssSelector("article > ul > li:nth-child(2)")
                .orElseThrow();
        long cssMicros = (System.nanoTime() - started) / 1000;
        report("CSS selector article > ul > li:nth-child(2) matched second item in "
                + cssMicros + " us", "\u4e59".equals(css.textContent()));

        // Scoped element search stays within the receiver's subtree.
        Element article = document.findElementById("main").orElseThrow();
        report("Scoped findElementsByTagName on article finds 3 li elements",
                article.findElementsByTagName("li").size() == 3);
        report("Scoped findElementsByTagName on footer finds 0 li elements",
                document.findElementByTagName("footer").orElseThrow()
                        .findElementsByTagName("li").isEmpty());

        // Compound XPath query matching exact UTF-8 text content.
        started = System.nanoTime();
        XPathResult single = document.evaluate(
                "//ul/li[normalize-space(text())='\u4e59']", XPathResultType.FIRST_ORDERED_NODE);
        long xpathMicros = (System.nanoTime() - started) / 1000;
        report("XPath FIRST_ORDERED_NODE matched target element in " + xpathMicros + " us",
                single.isSingleNode()
                        && single.asSingleNode().orElseThrow() == css);

        XPathResult snapshot = document.evaluate("//li", XPathResultType.ORDERED_NODE_SNAPSHOT);
        report("XPath ORDERED_NODE_SNAPSHOT returned " + snapshot.asSnapshotNodes().size() + " nodes",
                snapshot.isSnapshotNodes() && snapshot.asSnapshotNodes().size() == 3);

        XPathResult count = document.evaluate("count(//li)");
        report("XPath number evaluation returned " + count.asNumber(),
                count.isNumber() && count.asNumber() == 3.0);

        XPathResult text = document.evaluate("string(//article/@id)");
        report("XPath string evaluation returned \"" + text.asString() + "\"",
                text.isString() && "main".equals(text.asString()));

        XPathResult flag = document.evaluate("count(//li) > 2");
        report("XPath boolean evaluation returned " + flag.asBoolean(),
                flag.isBoolean() && flag.asBoolean());

        XPathResult iterator = document.evaluate("//li", XPathResultType.ORDERED_NODE_ITERATOR);
        StringBuilder joined = new StringBuilder();
        Optional<Node> next = iterator.iterateNext();
        while (next.isPresent()) {
            joined.append(next.get().textContent());
            next = iterator.iterateNext();
        }
        report("XPath ORDERED_NODE_ITERATOR traversed all 3 items in order",
                "\u7532\u4e59\u4e19".contentEquals(joined));

        String wrongType = tryRun(() -> document.evaluate("count(//li)").asString());
        report("Reading XPath result with mismatched type throws " + wrongType,
                wrongType != null && wrongType.startsWith("XPathException"));

        String badExpression = tryRun(() -> document.evaluate("not valid XPath ((("));
        report("Invalid XPath expression throws " + oneLine(badExpression),
                badExpression != null && badExpression.startsWith("XPathException"));

        // Element IDs containing embedded double quotes and UTF-8 characters must not break selector escaping.
        Element tricky = document.findElementById("\u5e26\"\u5f15\u53f7").orElseThrow();
        report("findElementById handles ID containing quotes: " + tricky.nodeName(),
                "SPAN".equals(tricky.nodeName()));
    }

    /** 4. Reading and writing innerHtml, outerHtml, and innerText. */
    private static void checkContent(Browser browser, Frame frame) throws Exception {
        System.out.println("\n4. HTML and text content operations");

        Document document = frame.document().orElseThrow();
        Element list = document.findElementByTagName("ul").orElseThrow();

        report("Read innerHtml contains expected li markup",
                list.innerHtml().contains("<li class=\"\u9879\">\u7532</li>"));
        report("Read outerHtml starts with enclosing <ul> tag", list.outerHtml().startsWith("<ul>"));
        report("Read innerText contains expected item text",
                list.innerText().contains("\u7532"));

        report("Writing innerHtml returns true",
                list.innerHtml("<li>\u4e01</li><li>\u620a</li>"));
        Object counted = browser.executeJavaScript("document.querySelectorAll('ul li').length")
                .get(10, TimeUnit.SECONDS);
        report("Page now has " + counted + " li elements after innerHtml update",
                counted instanceof Number number && number.intValue() == 2);
        report("DOM findElementsByTagName also sees 2 li elements",
                list.findElementsByTagName("li").size() == 2);

        Element header = document.findElementByTagName("header").orElseThrow();
        report("Writing innerText returns true", header.innerText("Updated heading"));
        Object headerText = browser.executeJavaScript(
                "document.querySelector('header').innerText").get(10, TimeUnit.SECONDS);
        report("Page header innerText is \"" + headerText + "\"",
                "Updated heading".equals(headerText));

        Element footerSpan = document.findElementByCssSelector("footer > span").orElseThrow();
        report("Writing outerHtml replaces the element and returns true",
                footerSpan.outerHtml("<b id=\"\u6362\u6765\u7684\">New footer</b>"));
        Object replaced = browser.executeJavaScript(
                "document.querySelector('footer').innerHTML").get(10, TimeUnit.SECONDS);
        report("Page footer innerHTML reflects replacement element",
                String.valueOf(replaced).contains("\u6362\u6765\u7684")
                        && String.valueOf(replaced).contains("New footer"));
        report("Replaced span is no longer present in the document",
                document.findElementByCssSelector("footer > span").isEmpty());

        Element root = document.documentElement().orElseThrow();
        report("Writing outerHtml on documentElement is rejected and returns false",
                !root.outerHtml("<html></html>"));
    }

    /** 5. Creating/attaching nodes (verified via framebuffer pixels), geometry, focus, scroll, and click. */
    private static void checkStructure(Browser browser, Frame frame, Path page) throws Exception {
        System.out.println("\n5. Structural mutations and element actions");

        Document document = frame.document().orElseThrow();
        Element body = document.findElementByTagName("body").orElseThrow();

        // Create a fixed-position solid red box, attach it to body, and sample the framebuffer pixel
        // to confirm it actually rendered on screen.
        Element box = document.createElement("div");
        box.putAttribute("id", "\u9a8c\u6536\u65b9\u5757");
        box.putAttribute("style",
                "position:fixed;left:40px;top:60px;width:120px;height:80px;"
                        + "background:#ff0000;z-index:9999");
        report("Newly created detached element has no parent", box.parent().isEmpty());
        report("appendChild attaches element to body", body.appendChild(box));
        report("Attached element's parent is body", box.parent().orElseThrow() == body);

        int pixel = waitForPixel(browser, 100, 100, 0xFFFF0000);
        report("Framebuffer pixel at (100,100) is " + String.format("#%06X", pixel & 0xFFFFFF)
                + ", confirming newly attached element rendered", (pixel & 0xFFFFFF) == 0xFF0000);

        // Verify boundingClientRect matches the page's own measurement.
        io.vlinx.webview.ui.Rect rect = box.boundingClientRect();
        Object fromPage = browser.executeJavaScript(
                "(function(){var r=document.getElementById('\u9a8c\u6536\u65b9\u5757').getBoundingClientRect();"
                        + "return [r.x,r.y,r.width,r.height].join(',');})()")
                .get(10, TimeUnit.SECONDS);
        report("boundingClientRect returned " + rect + ", matching page " + fromPage,
                "40,60,120,80".equals(fromPage) && rect.x() == 40 && rect.y() == 60
                        && rect.width() == 120 && rect.height() == 80);

        // Text node creation and insertion.
        Node text = document.createTextNode("Inserted text");
        Element paragraph = document.findElementByTagName("p").orElseThrow();
        report("appendChild attaches text node to paragraph", paragraph.appendChild(text));
        report("Paragraph textContent ends with \"" + paragraph.textContent() + "\"",
                paragraph.textContent().endsWith("Inserted text"));

        // Insert before a specific child.
        Element marker = document.createElement("i");
        marker.innerText("Inserted before");
        report("insertChild inserts before first child",
                body.insertChild(marker, body.children().get(0)));
        report("Inserted element is now first child", body.children().get(0) == marker);

        // Replace and remove child nodes.
        Element replacement = document.createElement("u");
        report("replaceChild replaces marker element", body.replaceChild(replacement, marker));
        report("First child is now U", "U".equals(body.children().get(0).nodeName()));
        report("removeChild detaches replacement element", body.removeChild(replacement));
        report("First child is no longer U", !"U".equals(body.children().get(0).nodeName()));
        report("removeChild on a non-child node returns false", !body.removeChild(replacement));

        // Focus: under OSR, the browser itself must hold focus for element focus() to take effect.
        browser.setFocus(true).get(5, TimeUnit.SECONDS);
        Element input = document.findElementByName("\u5173\u952e\u5b57").orElseThrow();
        input.focus();
        report("document.focusedElement equals focused input after focus()",
                document.focusedElement().orElse(null) == input);
        input.blur();
        report("document.focusedElement is empty after blur()", document.focusedElement().isEmpty());

        // Scroll into view.
        Element tail = document.createElement("div");
        tail.putAttribute("style", "height:3000px");
        body.appendChild(tail);
        Element footer = document.findElementByTagName("footer").orElseThrow();
        footer.scrollIntoView(Element.AlignTo.TOP);
        Object scrolled = browser.executeJavaScript("window.scrollY > 0").get(10, TimeUnit.SECONDS);
        report("Page scrolled after scrollIntoView", Boolean.TRUE.equals(scrolled));

        // Programmatic click() on an anchor triggers navigation.
        Element link = document.createElement("a");
        link.putAttribute("href", page.toUri() + "?clicked");
        link.innerText("Next page");
        body.appendChild(link);

        CompletableFuture<String> navigated = new CompletableFuture<>();
        Consumer<BrowserEvent> listener = event -> {
            if (event instanceof BrowserEvent.LoadFinished finished) {
                navigated.complete(finished.url());
            }
        };
        browser.addListener(listener);
        try {
            link.click();
            String url = navigated.get(20, TimeUnit.SECONDS);
            report("click() on anchor navigated to " + url, url.endsWith("?clicked"));
        } finally {
            browser.removeListener(listener);
        }
    }

    /** 6. Form controls, select options, same-origin iframe document, image pixels, and file inputs. */
    private static void checkForms(Browser browser, Frame frame) throws Exception {
        System.out.println("\n6. Form elements, iframes, and images");

        Document document = frame.document().orElseThrow();
        FormElement form = (FormElement) document.findElementByTagName("form").orElseThrow();
        report("Form method is " + form.method(), "post".equals(form.method()));
        // Matches JxBrowser: action() returns the raw action attribute rather than a resolved URL.
        report("Form action is raw attribute value: " + oneLine(form.action()),
                "submit.php".equals(form.action()));
        report("Form has " + form.controls().size() + " controls", form.controls().size() == 4);

        InputElement text = (InputElement) document.findElementByName("\u5173\u952e\u5b57").orElseThrow();
        report("Text input identifies as text/textField", text.isText() && text.isTextField()
                && !text.isCheckbox() && !text.isFile());
        report("Read initial input value \"" + text.value() + "\"", "Initial value".equals(text.value()));
        text.value("Updated value");
        Object readBack = browser.executeJavaScript(
                "document.getElementsByName('\u5173\u952e\u5b57')[0].value").get(10, TimeUnit.SECONDS);
        report("Updated input value read back from page is \"" + readBack + "\"",
                "Updated value".equals(readBack));
        report("Input control is enabled", text.isEnabled());
        report("Input control references its enclosing FormElement", text.form().orElseThrow() == form);

        InputElement box = (InputElement) document.findElementById("\u540c\u610f").orElseThrow();
        report("Checkbox input identifies as checkbox", box.isCheckbox());
        report("Checkbox is initially unchecked", !box.isChecked());
        box.check();
        Object checked = browser.executeJavaScript("document.getElementById('\u540c\u610f').checked")
                .get(10, TimeUnit.SECONDS);
        report("Checkbox is checked in both page and DOM after check()",
                Boolean.TRUE.equals(checked) && box.isChecked());
        box.uncheck();
        report("Checkbox is unchecked after uncheck()", !box.isChecked());

        InputElement disabled = (InputElement) document.findElementById("\u505c\u7528\u7684").orElseThrow();
        report("Disabled input reports isEnabled() == false", !disabled.isEnabled());

        SelectElement select = (SelectElement) document.findElementByTagName("select").orElseThrow();
        report("Select element has " + select.options().size() + " options",
                select.options().size() == 3);
        report("Select element is single-select", !select.isMultiple());
        OptionElement second = select.options().get(1);
        report("First option is selected by default",
                select.options().get(0).isSelected() && !second.isSelected());
        second.select();
        Object selected = browser.executeJavaScript("document.querySelector('select').value")
                .get(10, TimeUnit.SECONDS);
        report("Selecting second option updates page select value",
                "\u4e59".equals(selected) && second.isSelected() && "\u4e59".equals(select.value()));

        TextAreaElement area =
                (TextAreaElement) document.findElementByTagName("textarea").orElseThrow();
        area.value("Multi-line\ntext");
        report("Textarea round-trips multi-line value: \"" + oneLine(area.value()) + "\"",
                "Multi-line\ntext".equals(area.value()));

        // An iframe without src loads same-origin about:blank, exposing its contentDocument.
        FrameElement inner = (FrameElement) document.findElementById("\u5b50\u9875").orElseThrow();
        Document innerDocument = inner.contentDocument().orElseThrow();
        report("Obtained iframe contentDocument with nodeName " + innerDocument.nodeName(),
                innerDocument.type() == NodeType.DOCUMENT_NODE);
        Element innerBody = innerDocument.findElementByTagName("body").orElseThrow();
        innerBody.innerHtml("<p id='\u91cc\u9762\u7684'>Iframe content</p>");
        report("Wrote and read back content inside iframe document: \""
                        + innerDocument.findElementById("\u91cc\u9762\u7684").orElseThrow().textContent() + "\"",
                "Iframe content".equals(
                        innerDocument.findElementById("\u91cc\u9762\u7684").orElseThrow().textContent()));
        report("Iframe contentDocument is distinct from outer document",
                innerDocument != document);

        ImageElement image = (ImageElement) document.findElementById("\u5c0f\u56fe").orElseThrow();
        var bitmap = image.contents();
        // Matches JxBrowser: pixel format is premultiplied BGRA (byte 0 = blue, byte 2 = red).
        report("Extracted image bitmap of size " + bitmap.size() + ", first pixel RGB is "
                        + String.format("#%02X%02X%02X", bitmap.pixels()[2], bitmap.pixels()[1],
                        bitmap.pixels()[0]),
                bitmap.width() == 2 && bitmap.height() == 2
                        && (bitmap.pixels()[2] & 0xFF) == 0xFF
                        && (bitmap.pixels()[1] & 0xFF) == 0x00
                        && (bitmap.pixels()[0] & 0xFF) == 0x00);

        // Assigns a file path to a file input control without reading or writing the file on disk.
        String filePath = System.getProperty("user.home") + "/Temp/vlxb-dom-acceptance/a.txt";
        InputElement fileInput = (InputElement) document.findElementById("\u6587\u4ef6\u6846").orElseThrow();
        String setFileError = tryRun(() -> {
            fileInput.file(filePath);
            return null;
        });
        String fileReadBack = setFileError == null ? fileInput.file() : "";
        report("Assigned file path to file input and read it back: "
                        + oneLine(setFileError == null ? fileReadBack : setFileError),
                setFileError == null && fileReadBack.equals(filePath));
    }

    /** 7. DOM event listeners, coordinates, declarative preventDefault/stopPropagation, and removal. */
    private static void checkEvents(Browser browser, Frame frame) throws Exception {
        System.out.println("\n7. DOM events");

        Document document = frame.document().orElseThrow();
        Element target = document.findElementById("\u6309\u94ae").orElseThrow();

        BlockingQueue<Event> received = new LinkedBlockingQueue<>();
        Observer<Event> listener = received::add;
        target.addEventListener(EventType.CLICK, listener, false);
        report("eventListeners lists registered click listener",
                target.eventListeners(EventType.CLICK, false).size() == 1);

        // Trigger a real mouse click on the element's center.
        clickAt(browser, target);
        Event event = received.poll(10, TimeUnit.SECONDS);
        report("Java received click event", event != null);
        if (event == null) {
            return;
        }
        report("Event type is " + event.type(), EventType.CLICK.equals(event.type()));
        report("Event target is the clicked button", event.target().orElse(null) == target);
        report("Event currentTarget is the listener host node",
                event.currentTarget().orElse(null) == target);
        report("Event isTrusted is true for user-simulated mouse input", event.isTrusted());
        report("Event phase is " + event.phase(),
                event.phase() == EventPhase.AT_TARGET || event.phase() == EventPhase.BUBBLING_PHASE);
        report("Event is an instance of MouseEvent", event instanceof MouseEvent);
        if (event instanceof MouseEvent mouse) {
            io.vlinx.webview.ui.Rect rect = target.boundingClientRect();
            int centerX = rect.x() + rect.width() / 2;
            int centerY = rect.y() + rect.height() / 2;
            report("Mouse clientLocation " + mouse.clientLocation() + " falls inside button " + rect,
                    Math.abs(mouse.clientLocation().x() - centerX) <= 2
                            && Math.abs(mouse.clientLocation().y() - centerY) <= 2);
            report("Primary mouse button with clickCount " + mouse.clickCount(),
                    mouse.button() == MouseEvent.Button.MAIN && mouse.clickCount() == 1);
            report("No modifier keys held", !mouse.keyModifiers().isShiftDown()
                    && !mouse.keyModifiers().isControlDown());
        }

        // Calling preventDefault() imperatively inside an asynchronous Java listener must throw UnsupportedOperationException.
        String refused = tryRun(() -> {
            event.preventDefault();
            return null;
        });
        report("Imperative preventDefault() inside callback throws clear exception: " + oneLine(refused),
                refused != null && refused.startsWith("UnsupportedOperationException"));

        // Removing the listener stops further delivery.
        target.removeEventListener(EventType.CLICK, listener, false);
        report("eventListeners is empty after removeEventListener",
                target.eventListeners(EventType.CLICK, false).isEmpty());
        received.clear();
        clickAt(browser, target);
        report("No event delivered to Java after listener removal",
                received.poll(2, TimeUnit.SECONDS) == null);

        // Declarative preventDefault via EventOptions prevents link navigation.
        Element link = document.findElementById("\u4f1a\u8df3\u7684\u94fe\u63a5").orElseThrow();
        BlockingQueue<Event> linkEvents = new LinkedBlockingQueue<>();
        link.addEventListener(EventType.CLICK, linkEvents::add,
                EventOptions.builder().preventDefault(true).build());
        String urlBefore = browser.url();
        clickAt(browser, link);
        report("Java received click event on anchor", linkEvents.poll(10, TimeUnit.SECONDS) != null);
        Thread.sleep(500);
        report("Declarative preventDefault prevented navigation (still at " + oneLine(browser.url()) + ")",
                browser.url().equals(urlBefore));

        // Declarative stopPropagation on child prevents bubbling to parent.
        Element outer = document.findElementById("\u5916\u5c42").orElseThrow();
        Element innerButton = document.findElementById("\u5185\u5c42\u6309\u94ae").orElseThrow();
        BlockingQueue<Event> outerEvents = new LinkedBlockingQueue<>();
        outer.addEventListener(EventType.CLICK, outerEvents::add, false);
        innerButton.addEventListener(EventType.CLICK, e -> { },
                EventOptions.builder().stopPropagation(true).build());
        clickAt(browser, innerButton);
        report("Declarative stopPropagation on child blocked bubbling to outer container",
                outerEvents.poll(2, TimeUnit.SECONDS) == null);

        // Capturing phase listener.
        BlockingQueue<Event> captured = new LinkedBlockingQueue<>();
        outer.addEventListener(EventType.CLICK, captured::add, true);
        clickAt(browser, innerButton);
        Event capturedEvent = captured.poll(10, TimeUnit.SECONDS);
        report("Received event in capturing phase: "
                        + (capturedEvent == null ? "none" : capturedEvent.phase()),
                capturedEvent != null && capturedEvent.phase() == EventPhase.CAPTURING_PHASE);
        report("Captured event target is the inner button",
                capturedEvent != null && capturedEvent.target().orElse(null) == innerButton);

        // Keyboard events.
        Element field = document.findElementByName("\u5173\u952e\u5b57").orElseThrow();
        BlockingQueue<Event> keys = new LinkedBlockingQueue<>();
        field.addEventListener(EventType.KEY_DOWN, keys::add, false);
        browser.setFocus(true).get(5, TimeUnit.SECONDS);
        field.focus();
        report("Input field acquired focus", document.focusedElement().orElse(null) == field);
        // Send a complete key press sequence (RAW_KEY_DOWN, CHAR, KEY_UP) with platform native key code.
        int nativeA = NativeKeyCodes.fromSwing(java.awt.event.KeyEvent.VK_A);
        browser.sendKey(KeyEventKind.RAW_KEY_DOWN, 0x41, nativeA, 0, 'a', 'a').get(5, TimeUnit.SECONDS);
        browser.sendKey(KeyEventKind.CHAR, 0x41, nativeA, 0, 'a', 'a').get(5, TimeUnit.SECONDS);
        browser.sendKey(KeyEventKind.KEY_UP, 0x41, nativeA, 0, 'a', 'a').get(5, TimeUnit.SECONDS);
        Event keyEvent = keys.poll(10, TimeUnit.SECONDS);
        report("Received keydown KeyEvent", keyEvent instanceof KeyEvent);
        if (keyEvent instanceof KeyEvent key) {
            report("Key character is " + key.character() + " and code is " + key.code(),
                    "a".equals(key.character()) && "KeyA".equals(key.code()));
        }
    }

    /** 7b. Dispatching synthetic Java-constructed DOM events to both page and Java listeners. */
    private static void checkDispatch(Browser browser, Frame frame) throws Exception {
        System.out.println("\n7b. Dispatching Java-constructed DOM events");

        Document document = frame.document().orElseThrow();
        Element target = document.findElementById("\u666e\u901a\u6309\u94ae").orElseThrow();
        // Attach page-side JS listeners that record observed event fields onto data-* attributes.
        browser.executeJavaScript("""
                (function () {
                  var b = document.getElementById('\u666e\u901a\u6309\u94ae');
                  b.addEventListener('click', function (e) {
                    b.setAttribute('data-click', e.clientX + ',' + e.clientY + ',' + e.button
                        + ',' + e.detail + ',' + e.isTrusted + ',' + e.shiftKey);
                  });
                  b.addEventListener('my-event', function (e) {
                    b.setAttribute('data-detail', JSON.stringify(e.detail));
                    if (e.detail && e.detail.cancel) e.preventDefault();
                  });
                  b.addEventListener('keydown', function (e) {
                    b.setAttribute('data-key', e.key + '|' + e.code + '|' + e.ctrlKey);
                  });
                  b.addEventListener('wheel', function (e) {
                    b.setAttribute('data-wheel', e.deltaX + ',' + e.deltaY + ',' + e.deltaMode);
                  });
                  b.addEventListener('touchstart', function (e) {
                    b.setAttribute('data-touch', e.touches.length + ',' + e.touches[0].identifier
                        + ',' + e.touches[0].clientX + ',' + e.changedTouches.length);
                  });
                  return true;
                })()
                """).get(5, TimeUnit.SECONDS);

        // Synthetic MouseEvent observed by both page JS and Java listeners.
        BlockingQueue<Event> received = new LinkedBlockingQueue<>();
        target.addEventListener(EventType.CLICK, received::add, false);
        MouseEvent click = document.createMouseEvent(EventType.CLICK, MouseEventParams.newBuilder()
                .uiEventModifierParams(UiEventModifierParams.newBuilder()
                        .eventParams(EventParams.newBuilder().bubbles(true).cancelable(true).build())
                        .keyModifiers(new KeyModifiers(false, false, true, false, false))
                        .build())
                .clientLocation(Point.of(12, 34))
                .button(MouseEvent.Button.MAIN)
                .clickCount(2)
                .build());
        report("Newly created event before dispatch has phase NONE, empty target, and isTrusted=false",
                click.phase() == EventPhase.NONE && click.target().isEmpty() && !click.isTrusted());
        boolean notCanceled = target.dispatch(click);
        report("dispatch() returns true when default is not prevented", notCanceled);
        String pageSaw = target.attributeValue("data-click");
        report("Page listener received synthetic click: " + pageSaw,
                "12,34,0,2,false,true".equals(pageSaw));
        Event javaSaw = received.poll(10, TimeUnit.SECONDS);
        report("Java listener also received MouseEvent", javaSaw instanceof MouseEvent);
        if (javaSaw instanceof MouseEvent mouse) {
            report("Java listener observed matching fields: " + mouse.clientLocation()
                            + ", clickCount=" + mouse.clickCount() + ", isTrusted=" + mouse.isTrusted(),
                    mouse.clientLocation().equals(Point.of(12, 34)) && mouse.clickCount() == 2
                            && !mouse.isTrusted() && mouse.keyModifiers().isShiftDown());
        }

        // CustomEvent with structured Map payload (including UTF-8 values) and preventDefault() return value.
        EventType myEvent = EventType.of("my-event");
        BlockingQueue<Event> customs = new LinkedBlockingQueue<>();
        target.addEventListener(myEvent, customs::add, false);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("name", "\u5f20\u4e09");
        payload.put("count", 3);
        payload.put("tags", List.of("\u7532", "\u4e59"));
        payload.put("cancel", true);
        CustomEvent custom = document.createCustomEvent(myEvent, CustomEventParams.newBuilder()
                .eventParams(EventParams.newBuilder().cancelable(true).build())
                .detail(payload)
                .build());
        boolean customResult = target.dispatch(custom);
        String detailSeen = target.attributeValue("data-detail");
        report("Page received CustomEvent JSON detail payload accurately",
                "{\"name\":\"\u5f20\u4e09\",\"count\":3,\"tags\":[\"\u7532\",\"\u4e59\"],\"cancel\":true}"
                        .equals(detailSeen));
        report("dispatch() returns false when page listener calls preventDefault()", !customResult);
        Event customSeen = customs.poll(10, TimeUnit.SECONDS);
        report("Java received CustomEvent", customSeen instanceof CustomEvent);
        if (customSeen instanceof CustomEvent ce) {
            Object detail = ce.detail();
            report("CustomEvent detail deserialized back to matching Map in Java",
                    detail instanceof Map<?, ?> map && "\u5f20\u4e09".equals(map.get("name"))
                            && Long.valueOf(3).equals(map.get("count"))
                            && List.of("\u7532", "\u4e59").equals(map.get("tags")));
        }

        // Synthetic KeyEvent and WheelEvent.
        target.dispatch(document.createKeyDownEvent(KeyEventParams.newBuilder()
                .uiEventModifierParams(UiEventModifierParams.newBuilder()
                        .keyModifiers(new KeyModifiers(false, false, false, true, false)).build())
                .code("KeyQ").character("q").build()));
        String keySeen = target.attributeValue("data-key");
        report("Page received synthetic keyboard event: " + keySeen, "q|KeyQ|true".equals(keySeen));
        target.dispatch(document.createWheelEvent(EventType.of("wheel"), WheelEventParams.newBuilder()
                .deltaX(1.5).deltaY(-40).deltaMode(WheelEvent.DeltaMode.LINE).build()));
        String wheelSeen = target.attributeValue("data-wheel");
        report("Page received synthetic wheel event: " + wheelSeen, "1.5,-40,1".equals(wheelSeen));

        // Synthetic TouchEvent delivered to both page and Java listeners.
        BlockingQueue<Event> touches = new LinkedBlockingQueue<>();
        EventType touchStart = EventType.of("touchstart");
        target.addEventListener(touchStart, touches::add, false);
        TouchPoint finger = TouchPoint.newBuilder(7, Point.of(50, 60), TouchPoint.State.PRESSED)
                .positionInWidget(Point.of(50, 60))
                .radiusX(4).radiusY(5).force(0.5f).build();
        target.dispatch(document.createTouchEvent(touchStart,
                TouchEventParams.newBuilder(List.of(finger)).build()));
        String touchSeen = target.attributeValue("data-touch");
        report("Page received synthetic touch event: " + touchSeen, "1,7,50,1".equals(touchSeen));
        Event touchEvent = touches.poll(10, TimeUnit.SECONDS);
        report("Java received TouchEvent", touchEvent instanceof TouchEvent);
        if (touchEvent instanceof TouchEvent te) {
            report("TouchPoint list reconstructed accurately: " + te.touches(),
                    te.touches().size() == 1 && te.touches().get(0).id() == 7
                            && te.touches().get(0).positionInWidget().equals(Point.of(50, 60))
                            && te.touches().get(0).state() == TouchPoint.State.PRESSED
                            && te.changedTouches().size() == 1);
        }

        // Re-dispatching an event received from the page must be rejected.
        String refused = tryRun(() -> target.dispatch(javaSaw));
        report("Re-dispatching a page-originated event is rejected: " + oneLine(refused),
                refused != null && refused.startsWith("DomException"));
    }

    /** 7c. Host-injected touch and mouse enter/exit events arrive in the page as trusted events. */
    private static void checkInjectedTouchAndHover(Browser browser, Frame frame) throws Exception {
        System.out.println("\n7c. Host-injected touch and hover events");

        Document document = frame.document().orElseThrow();
        Element target = document.findElementById("\u666e\u901a\u6309\u94ae").orElseThrow();
        browser.executeJavaScript("""
                (function () {
                  var b = document.getElementById('\u666e\u901a\u6309\u94ae');
                  var log = [];
                  ['touchstart', 'touchmove', 'touchend', 'touchcancel'].forEach(function (name) {
                    b.addEventListener(name, function (e) {
                      log.push(name + ':' + e.touches.length + ':' + e.changedTouches.length
                          + ':' + e.changedTouches[0].identifier + ':' + e.isTrusted);
                      b.setAttribute('data-touchlog', log.join(' '));
                    });
                  });
                  var hover = [];
                  ['mouseenter', 'mouseleave'].forEach(function (name) {
                    b.addEventListener(name, function (e) {
                      hover.push(name + ':' + e.isTrusted);
                      b.setAttribute('data-hover', hover.join(' '));
                    });
                  });
                  return true;
                })()
                """).get(5, TimeUnit.SECONDS);

        io.vlinx.webview.ui.Rect rect = target.boundingClientRect();
        Point center = Point.of(rect.x() + rect.width() / 2, rect.y() + rect.height() / 2);
        TouchPoint down = TouchPoint.newBuilder(1, center, TouchPoint.State.PRESSED)
                .positionInWidget(center).build();
        browser.dispatch(TouchStarted.newBuilder(List.of(down)).build()).get(5, TimeUnit.SECONDS);
        // Move distance must exceed the engine's touch slop threshold so touchmove is not suppressed.
        TouchPoint moved = TouchPoint.newBuilder(1, Point.of(center.x() + 40, center.y() + 30),
                TouchPoint.State.MOVED).positionInWidget(Point.of(center.x() + 40, center.y() + 30)).build();
        browser.dispatch(TouchMoved.newBuilder(List.of(moved)).build()).get(5, TimeUnit.SECONDS);
        TouchPoint up = TouchPoint.newBuilder(1, moved.positionInWidget(), TouchPoint.State.RELEASED)
                .positionInWidget(moved.positionInWidget()).build();
        browser.dispatch(TouchEnded.newBuilder(List.of())
                .changedTouches(List.of(up)).build()).get(5, TimeUnit.SECONDS);
        String touchLog = waitAttribute(target, "data-touchlog", "touchend");
        // The engine assigns touch identifiers starting from 0 consistently across start/move/end.
        String[] steps = touchLog.split(" ");
        String firstId = steps[0].split(":").length > 3 ? steps[0].split(":")[3] : "?";
        report("Page received trusted touchstart, touchmove, and touchend for the same touch point: "
                        + touchLog,
                steps.length == 3
                        && steps[0].equals("touchstart:1:1:" + firstId + ":true")
                        && steps[1].equals("touchmove:1:1:" + firstId + ":true")
                        && steps[2].equals("touchend:0:1:" + firstId + ":true"));

        // Touch cancellation.
        browser.dispatch(TouchStarted.newBuilder(List.of(down)).build()).get(5, TimeUnit.SECONDS);
        browser.dispatch(TouchCanceled.newBuilder(List.of())
                .changedTouches(List.of(TouchPoint.newBuilder(1, center, TouchPoint.State.CANCELLED)
                        .positionInWidget(center).build()))
                .build()).get(5, TimeUnit.SECONDS);
        touchLog = waitAttribute(target, "data-touchlog", "touchcancel");
        report("Page received touchcancel: " + touchLog.substring(touchLog.lastIndexOf(' ') + 1),
                touchLog.matches(".*touchcancel:0:1:\\d+:true$"));

        // Mouse enter and exit.
        browser.dispatch(MouseEntered.newBuilder(center).build()).get(5, TimeUnit.SECONDS);
        waitAttribute(target, "data-hover", "mouseenter");
        browser.dispatch(MouseExited.newBuilder(Point.of(-1, -1)).build()).get(5, TimeUnit.SECONDS);
        String hover = waitAttribute(target, "data-hover", "mouseleave");
        report("Mouse enter and leave delivered to page: " + hover,
                "mouseenter:true mouseleave:true".equals(hover));
        Object hovering = browser.executeJavaScript(
                "document.getElementById('\u666e\u901a\u6309\u94ae').matches(':hover')")
                .get(5, TimeUnit.SECONDS);
        report("Button is no longer in :hover state after MouseExited", Boolean.FALSE.equals(hovering));
    }

    /** Polls up to 2 seconds until an element attribute contains {@code expected}. */
    private static String waitAttribute(Element element, String name, String expected)
            throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            String value = element.attributeValue(name);
            if (value != null && value.contains(expected)) {
                return value;
            }
            Thread.sleep(20);
        }
        String value = element.attributeValue(name);
        return value == null ? "" : value;
    }

    /** 7d. Frame hierarchy, editor commands, point inspection, and render process info. */
    private static void checkFrameTreeAndCommands(Browser browser, Frame frame) throws Exception {
        System.out.println("\n7d. Frame hierarchy, editor commands, and point inspection");

        Document document = frame.document().orElseThrow();
        report("Frame.browser() points back to this Browser instance", frame.browser() == browser);
        report("Main frame parent() is empty", frame.parentAsync().get(5, TimeUnit.SECONDS).isEmpty());
        // Insert a second named iframe; assign name before attaching because CEF records the frame
        // name in the browser process at frame creation time.
        browser.executeJavaScript("""
                (function () {
                  var f = document.createElement('iframe');
                  f.name = 'subframe';
                  f.srcdoc = '<p id=inner>Subframe content</p>';
                  document.body.appendChild(f);
                  return true;
                })()
                """).get(5, TimeUnit.SECONDS);
        Thread.sleep(500);
        List<Frame> children = frame.childrenAsync().get(5, TimeUnit.SECONDS);
        report("children() listed " + children.size() + " child frames (2 iframes total)",
                children.size() == 2);
        Frame named = null;
        for (Frame child : children) {
            if ("subframe".equals(child.nameAsync().get(5, TimeUnit.SECONDS))) {
                named = child;
            }
        }
        report("Found named child frame \"subframe\"", named != null);
        if (named != null) {
            Frame child = named;
            report("Child frame name is \"" + child.nameAsync().get(5, TimeUnit.SECONDS)
                            + "\" and isMainFrame is false",
                    "subframe".equals(child.nameAsync().get(5, TimeUnit.SECONDS)) && !child.isMainFrame()
                            && !child.isMain());
            String childText = child.textAsync().get(5, TimeUnit.SECONDS);
            report("Child frame plain text retrieved: " + oneLine(childText),
                    childText.contains("Subframe content"));
            Optional<Frame> parent = child.parentAsync().get(5, TimeUnit.SECONDS);
            report("Child frame parent() points back to main frame",
                    parent.isPresent() && parent.get() == frame);
            report("Child frame has no child frames",
                    child.childrenAsync().get(5, TimeUnit.SECONDS).isEmpty());
            report("Child frame document() belongs to the child frame",
                    child.document().isPresent() && child.document().get().frame().equals(child));
        }

        // Editor commands on a contentEditable element.
        browser.executeJavaScript("""
                (function () {
                  var d = document.createElement('div');
                  d.id = '\u7f16\u8f91\u533a'; d.contentEditable = 'true'; d.textContent = 'Editable text';
                  document.body.appendChild(d);
                  d.focus();
                  var r = document.createRange(); r.selectNodeContents(d);
                  var s = window.getSelection(); s.removeAllRanges(); s.addRange(r);
                  return document.activeElement === d;
                })()
                """).get(5, TimeUnit.SECONDS);
        report("isCommandEnabled(BOLD) is true inside contentEditable selection",
                frame.isCommandEnabledAsync(EditorCommand.Name.BOLD).get(5, TimeUnit.SECONDS));
        boolean bolded = frame.executeAsync(EditorCommand.bold()).get(5, TimeUnit.SECONDS);
        Element editor = document.findElementById("\u7f16\u8f91\u533a").orElseThrow();
        report("execute(bold) returned " + bolded + " and produced " + oneLine(editor.innerHtml()),
                bolded && editor.innerHtml().matches("(?s).*<b>Editable text</b>.*"));
        frame.executeAsync(EditorCommand.selectAll()).get(5, TimeUnit.SECONDS);
        frame.executeAsync(EditorCommand.foregroundColor(io.vlinx.webview.ui.Color.rgb(1f, 0f, 0f)))
                .get(5, TimeUnit.SECONDS);
        report("foregroundColor command applied: " + oneLine(editor.innerHtml()),
                editor.innerHtml().contains("color: rgb(255, 0, 0)")
                        || editor.innerHtml().contains("color=\"#ff0000\""));
        frame.executeAsync(EditorCommand.insertText("Appended")).get(5, TimeUnit.SECONDS);
        report("insertText replaced selection: " + oneLine(editor.innerText()),
                "Appended".equals(editor.innerText().trim()));
        frame.executeAsync(EditorCommand.undo()).get(5, TimeUnit.SECONDS);
        Thread.sleep(200);
        report("undo restored previous text: " + oneLine(editor.innerText()),
                editor.innerText().contains("Editable text"));
        // Blink editor commands not exposed via document.execCommand are routed via DevTools Input.
        boolean selectLine = frame.executeAsync(EditorCommand.selectLine()).get(5, TimeUnit.SECONDS);
        report("Blink editor command selectLine executed",
                selectLine && EditorCommand.Name.SELECT_LINE.isSupported());

        // Point inspection.
        Element link = document.findElementById("\u4f1a\u8df3\u7684\u94fe\u63a5").orElseThrow();
        io.vlinx.webview.ui.Rect rect = link.boundingClientRect();
        PointInspection onLink = frame.inspect(rect.x() + rect.width() / 2, rect.y() + rect.height() / 2);
        report("Point inspection on anchor hit " + onLink.node().map(Node::nodeName).orElse("none")
                        + " with link URL " + oneLine(onLink.absoluteLinkUrl()),
                onLink.node().orElse(null) == link && onLink.urlElement().orElse(null) == link
                        && onLink.absoluteLinkUrl().endsWith("?jumped")
                        && onLink.absoluteImageUrl().isEmpty());
        Element image = document.findElementById("\u5c0f\u56fe").orElseThrow();
        rect = image.boundingClientRect();
        PointInspection onImage = frame.inspect(Point.of(rect.x() + 1, rect.y() + 1));
        report("Point inspection on image returned data:image URL with no link",
                onImage.node().orElse(null) == image && onImage.absoluteImageUrl().startsWith("data:image/png")
                        && onImage.urlElement().isEmpty() && onImage.absoluteLinkUrl().isEmpty());
        PointInspection outside = frame.inspect(-50, -50);
        report("Point inspection outside viewport returned empty node", outside.node().isEmpty());

        // Render process PID.
        int pid = frame.renderProcess().pid();
        report("Render process PID is " + pid + " (distinct from Java process)",
                pid > 0 && pid != ProcessHandle.current().pid());
    }

    /** Sends a synthetic left mouse click at the center of {@code element}. */
    private static void clickAt(Browser browser, Element element) throws Exception {
        io.vlinx.webview.ui.Rect rect = element.boundingClientRect();
        int x = rect.x() + rect.width() / 2;
        int y = rect.y() + rect.height() / 2;
        browser.sendMouseMove(x, y, 0).get(5, TimeUnit.SECONDS);
        browser.sendMousePress(x, y, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
        browser.sendMouseRelease(x, y, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
    }

    /** 8. Same DOM node resolves to the same Java object identity; closed handles throw ObjectClosedException. */
    private static void checkIdentityAndClose(Browser browser, Frame frame) throws Exception {
        System.out.println("\n8. Node identity and close()");

        Document document = frame.document().orElseThrow();
        Element root = document.documentElement().orElseThrow();
        Node bodyOnce = findByName(root, "BODY");
        Node bodyAgain = findByName(document.documentElement().orElseThrow(), "BODY");
        report("Fetching the same element twice returns the identical Java reference",
                bodyOnce == bodyAgain);
        report("Fetching frame.document() twice returns the identical Document reference",
                frame.document().orElseThrow() == document);

        Node comment = null;
        for (Node child : bodyOnce.children()) {
            if (child.type() == NodeType.COMMENT_NODE) {
                comment = child;
            }
        }
        Node closing = comment == null ? bodyOnce.children().get(0) : comment;
        closing.close();
        report("isClosed() is true after close()", closing.isClosed());
        report("Calling close() again is idempotent",
                tryRun(() -> { closing.close(); return null; }) == null);

        String failure = tryRun(closing::nodeValue);
        report("Accessing a closed node throws " + failure,
                failure != null && failure.startsWith("ObjectClosedException")
                        && failure.contains("already closed"));

        // Closing releases only the Java/renderer handle; the underlying DOM node remains in the page.
        Node refetched = bodyOnce.children().stream()
                .filter(node -> node.type() == NodeType.COMMENT_NODE).findFirst().orElse(null);
        report("Re-querying the page returns a fresh handle for the underlying DOM node",
                refetched != null && refetched != closing);
    }

    /** 9. Navigating invalidates all previously acquired DOM node handles automatically. */
    private static void checkInvalidationOnNavigation(Browser browser, Frame frame, Path page)
            throws Exception {
        System.out.println("\n9. Automatic node invalidation on navigation");

        // Same-origin navigation: frame persists while the renderer reports V8 context release.
        Document sameOrigin = frame.document().orElseThrow();
        Element sameOriginRoot = sameOrigin.documentElement().orElseThrow();
        navigateAndWait(browser, page.toUri() + "?second");
        waitClosed(sameOriginRoot);
        report("Old node invalidated after same-origin navigation (renderer context release)",
                sameOriginRoot.isClosed());

        // Cross-origin navigation: render process swaps and browser process detects frame disconnect.
        Document before = frame.document().orElseThrow();
        Element root = before.documentElement().orElseThrow();
        int liveBefore = countLive(browser);

        navigateAndWait(browser, "https://example.com");
        waitClosed(root);
        report("Old node invalidated after cross-site navigation (frame disconnect)",
                root.isClosed());
        String failure = tryRun(root::nodeValue);
        report("Accessing node from previous page throws " + failure,
                failure != null && failure.startsWith("ObjectClosedException")
                        && failure.contains("page has navigated"));
        report("Previous Document handle is also closed", before.isClosed());

        int liveAfter = countLive(browser);
        report("Cleared " + liveBefore + " live node(s) from previous page; remaining=" + liveAfter,
                liveAfter == 0);
    }

    /** 10. Traverse a real external web page to verify behavior beyond synthetic test markup. */
    private static void checkRealSite(Browser browser, Frame frame) throws Exception {
        System.out.println("\n10. Live external page traversal");

        Document document = frame.document().orElseThrow();
        Element root = document.documentElement().orElseThrow();

        long started = System.nanoTime();
        List<Node> all = new ArrayList<>();
        walk(root, all);
        long millis = (System.nanoTime() - started) / 1_000_000;
        long elements = all.stream().filter(node -> node.type() == NodeType.ELEMENT_NODE).count();

        Object expected = browser.executeJavaScript("document.querySelectorAll('*').length")
                .get(10, TimeUnit.SECONDS);
        report("Traversed " + elements + " elements on example.com, page counted " + expected
                        + " (" + all.size() + " total nodes in " + millis + " ms, avg "
                        + String.format("%.2f", millis * 1000.0 / Math.max(1, all.size()))
                        + " us/node)",
                expected instanceof Number number && number.intValue() == elements);

        Object title = browser.executeJavaScript("document.title").get(10, TimeUnit.SECONDS);
        Node titleNode = findByName(root, "TITLE");
        report("Document title read via DOM is \"" + titleNode.textContent() + "\"",
                String.valueOf(title).equals(titleNode.textContent()));
    }

    // ---------------------------------------------------------------- Helpers

    /**
     * Polls the shared-memory framebuffer until the specified logical coordinate matches
     * {@code expected} RGB color (accounting for Retina scale factor), returning the sampled pixel.
     */
    private static int waitForPixel(Browser browser, int logicalX, int logicalY, int expected)
            throws InterruptedException {
        int last = 0;
        for (int attempt = 0; attempt < 200; attempt++) {
            var frames = browser.frameBuffer();
            int[] pixels = new int[frames.width() * frames.height()];
            if (frames.poll(pixels)) {
                int x = (int) Math.round(logicalX * frames.scaleFactor());
                int y = (int) Math.round(logicalY * frames.scaleFactor());
                last = pixels[y * frames.width() + x];
                if ((last & 0xFFFFFF) == (expected & 0xFFFFFF)) {
                    return last;
                }
            }
            Thread.sleep(25);
        }
        return last;
    }

    /** Waits briefly for asynchronous context-release notification from the native host. */
    private static void waitClosed(Node node) throws InterruptedException {
        for (int i = 0; i < 100 && !node.isClosed(); i++) {
            Thread.sleep(20);
        }
    }

    private static void walk(Node node, List<Node> collected) {
        collected.add(node);
        for (Node child : node.children()) {
            walk(child, collected);
        }
    }

    private static Node findByName(Node root, String nodeName) {
        if (nodeName.equals(root.nodeName())) {
            return root;
        }
        for (Node child : root.children()) {
            Node found = findByName(child, nodeName);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static int countLive(Browser browser) {
        return browser.mainFrame().map(Frame::liveNodeCount).orElse(-1);
    }

    /** Executes {@code action}, returning {@code null} on success or {@code "SimpleClassName: message"} on exception. */
    private static String tryRun(java.util.concurrent.Callable<?> action) {
        try {
            action.call();
            return null;
        } catch (Exception e) {
            return e.getClass().getSimpleName() + ": " + e.getMessage();
        }
    }

    private static String oneLine(Object value) {
        String text = String.valueOf(value).replaceAll("\\s+", " ").trim();
        return text.length() > 90 ? text.substring(0, 90) + "..." : text;
    }

    private static String quote(String text) {
        return "'" + text.replace("\\", "\\\\").replace("'", "\\'") + "'";
    }

    private static void navigateAndWait(Browser browser, String url) throws Exception {
        CompletableFuture<Void> done = new CompletableFuture<>();
        Consumer<BrowserEvent> listener = event -> {
            if (event instanceof BrowserEvent.LoadFinished) {
                done.complete(null);
            }
        };
        browser.addListener(listener);
        try {
            browser.navigate(url).get(10, TimeUnit.SECONDS);
            done.get(30, TimeUnit.SECONDS);
        } finally {
            browser.removeListener(listener);
        }
        System.out.println("      Navigated to " + url);
    }

    private static Path writePage() throws Exception {
        Path path = WORK_DIR.resolve("dom.html");
        Files.writeString(path, """
                <!doctype html>
                <html lang="en">
                <head><meta charset="utf-8"><title>DOM Acceptance Page</title></head>
                <body>
                  <!--This is a comment-->
                  <header><h1>Heading</h1></header>
                  <article id="main" class="\u6b63\u6587" data-empty="">
                    <p>Sample paragraph</p>
                    <ul><li class="\u9879">\u7532</li><li class="\u9879">\u4e59</li><li class="\u9879">\u4e19</li></ul>
                    <form method="post" action="submit.php">
                      <input type="text" name="\u5173\u952e\u5b57" value="Initial value">
                      <input type="checkbox" id="\u540c\u610f">
                      <input type="text" id="\u505c\u7528\u7684" disabled>
                      <select><option value="\u7532">\u7532</option><option value="\u4e59">\u4e59</option>
                        <option value="\u4e19">\u4e19</option></select>
                    </form>
                    <textarea></textarea>
                    <input type="file" id="\u6587\u4ef6\u6846">
                    <span id='\u5e26"\u5f15\u53f7'>Quote test</span>
                    <button id="\u6309\u94ae">Button</button>
                    <button id="\u666e\u901a\u6309\u94ae">Plain button</button>
                    <div id="\u5916\u5c42"><button id="\u5185\u5c42\u6309\u94ae">Inner</button></div>
                    <a id="\u4f1a\u8df3\u7684\u94fe\u63a5" href="?jumped">Jump link</a>
                    <iframe id="\u5b50\u9875" style="width:100px;height:60px"></iframe>
                    <img id="\u5c0f\u56fe" src="data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAYAAABytg0kAAAAEUlEQVR4nGP4z8DwH4QZYAwAR8oH+WdZbrcAAAAASUVORK5CYII=">
                  </article>
                  <footer><span>Footer</span></footer>
                </body>
                </html>
                """);
        return path;
    }

    private static void report(String description, boolean passed) {
        System.out.println("  " + (passed ? "[PASS]" : "[FAIL]") + "  " + description);
        if (!passed) {
            failures.add(description);
        }
    }

    private DomAcceptance() {
    }
}
