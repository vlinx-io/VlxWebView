package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.dom.Attribute;
import io.vlinx.webview.dom.Document;
import io.vlinx.webview.dom.Element;
import io.vlinx.webview.dom.ElementAttributes;
import io.vlinx.webview.frame.Frame;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/** ElementAttributes and the singular SearchContext finders on a real page. */
public final class DomAttributesSearchAcceptance {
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

    private static boolean unsupported(Runnable action) {
        try { action.run(); return false; }
        catch (UnsupportedOperationException expected) { return true; }
    }

    private static Object eval(Frame frame, String code) throws Exception {
        return frame.executeJavaScriptAsync(code).get(15, TimeUnit.SECONDS);
    }

    private static void attributes(Frame frame, Document document) throws Exception {
        Element el = document.findElementById("target").orElseThrow();
        ElementAttributes attrs = el.attributes();
        check("element() is the owning element", attrs.element() == el);
        check("size counts attributes", attrs.size() == 4);
        check("get existing", "target".equals(attrs.get("id")) && "a b".equals(attrs.get("class")));
        check("get valueless attribute is empty", "".equals(attrs.get("hidden")));
        check("get missing attribute is empty", "".equals(attrs.get("nope")));
        check("contains existing / missing", attrs.contains("data-x") && !attrs.contains("nope"));
        attrs.put("data-new", "v1");
        check("put adds, visible in page", "v1".equals(eval(frame, "target.getAttribute('data-new')")) && attrs.size() == 5);
        attrs.put("data-new", "v2");
        check("put replaces", "v2".equals(attrs.get("data-new")) && attrs.size() == 5);
        attrs.put("disabled", "");
        check("put empty value for boolean attribute", attrs.contains("disabled")
                && Boolean.TRUE.equals(eval(frame, "target.hasAttribute('disabled')")));
        attrs.remove("disabled");
        attrs.remove("data-new");
        check("remove deletes, visible in page", !attrs.contains("data-new")
                && Boolean.FALSE.equals(eval(frame, "target.hasAttribute('data-new')")));
        int before = attrs.size();
        attrs.remove("never-there");
        check("remove missing is a no-op", attrs.size() == before);
        eval(frame, "target.setAttribute('data-live', 'from-page')");
        check("live view sees page changes", "from-page".equals(attrs.get("data-live")));

        Map<String, String> map = attrs.asMap();
        check("asMap content and document order", List.copyOf(map.keySet()).equals(
                List.of("id", "class", "hidden", "data-x", "data-live")) && "1".equals(map.get("data-x")));
        check("asMap immutable", unsupported(() -> map.put("k", "v")));
        List<Attribute> nodes = attrs.asNodes();
        check("asNodes one node per attribute", nodes.size() == 5);
        check("asNodes immutable", unsupported(() -> nodes.clear()));
        check("asNodes names match", nodes.get(0).nodeName().equals("id"));

        Element bare = document.findElementByTagName("span").orElseThrow();
        check("element without attributes: size 0, empty map and nodes",
                bare.attributes().size() == 0 && bare.attributes().asMap().isEmpty() && bare.attributes().asNodes().isEmpty());

        for (String bad : new String[] {"", " ", "\t"}) {
            check("get rejects blank name length " + bad.length(), iae(() -> attrs.get(bad)));
            check("put rejects blank name length " + bad.length(), iae(() -> attrs.put(bad, "v")));
            check("remove rejects blank name length " + bad.length(), iae(() -> attrs.remove(bad)));
            check("contains rejects blank name length " + bad.length(), iae(() -> attrs.contains(bad)));
        }
    }

    private static void finders(Document document) {
        Element section = document.findElementById("scope").orElseThrow();
        Object[][] cases = {
                {"findElementById", (Function<String, Optional<Element>>) section::findElementById, "inner", "nobody"},
                {"findElementByName", (Function<String, Optional<Element>>) section::findElementByName, "field", "nobody"},
                {"findElementByTagName", (Function<String, Optional<Element>>) section::findElementByTagName, "li", "table"},
                {"findElementByClassName", (Function<String, Optional<Element>>) section::findElementByClassName, "item", "nobody"},
                {"findElementByCssSelector", (Function<String, Optional<Element>>) section::findElementByCssSelector, "li.item", "li.none"},
        };
        for (Object[] c : cases) {
            String name = (String) c[0];
            @SuppressWarnings("unchecked")
            Function<String, Optional<Element>> find = (Function<String, Optional<Element>>) c[1];
            Optional<Element> hit = find.apply((String) c[2]);
            check(name + " finds an element", hit.isPresent());
            check(name + " returns the first match", hit.get().attributes().get("data-order").equals("1"));
            check(name + " empty Optional when nothing matches", find.apply((String) c[3]).isEmpty());
            check(name + " rejects empty string", iae(() -> find.apply("")));
        }
        check("search is limited to descendants", section.findElementById("outside").isEmpty()
                && document.findElementById("outside").isPresent());
        check("search does not match the context itself", section.findElementById("scope").isEmpty());
    }

    public static void main(String[] args) throws Exception {
        Path page = Files.createDirectories(Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-dom-attrs"))
                .resolve("page.html");
        Files.writeString(page, """
                <!doctype html><meta charset="utf-8"><title>attrs</title>
                <div id="target" class="a b" hidden data-x="1">t</div><span>bare</span>
                <p id="outside">o</p>
                <section id="scope">
                  <ul>
                    <li id="inner" name="field" class="item" data-order="1">one</li>
                    <li id="inner2" name="field" class="item" data-order="2">two</li>
                  </ul>
                  <input name="field" data-order="3">
                </section>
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
            Document document = frame.document().orElseThrow();
            attributes(frame, document);
            finders(document);
        } finally {
            browser.close();
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
