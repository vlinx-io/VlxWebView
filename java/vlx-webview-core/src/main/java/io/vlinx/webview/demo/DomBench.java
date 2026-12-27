package io.vlinx.webview.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.dom.Document;
import io.vlinx.webview.dom.Element;
import io.vlinx.webview.dom.Node;
import io.vlinx.webview.dom.XPathResultType;
import io.vlinx.webview.frame.Frame;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * DOM latency benchmark measuring attribute reads, CSS selector queries, XPath evaluations,
 * and full DOM tree traversal on a live page.
 */
public final class DomBench {

    public static void main(String[] args) throws Exception {
        String url = args.length > 0 ? args[0] : "https://example.com";
        CompletableFuture<Void> loaded = new CompletableFuture<>();
        try (Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url(url)
                .size(1280, 800)
                .listener(event -> {
                    if (event instanceof BrowserEvent.LoadFinished) {
                        loaded.complete(null);
                    }
                })
                .build())) {
            loaded.get(60, TimeUnit.SECONDS);
            Thread.sleep(1500);
            Frame frame = browser.mainFrame().orElseThrow();
            Document document = frame.document().orElseThrow();
            Element root = document.documentElement().orElseThrow();

            System.out.println("Page: " + browser.url());
            System.out.println("Total elements: " + browser.executeJavaScript(
                    "document.querySelectorAll('*').length").get(10, TimeUnit.SECONDS));

            time("Single attribute read (round-trip)", 200, () -> root.attributeValue("lang"));
            time("Single CSS query (findElementByCssSelector)", 200,
                    () -> document.findElementByCssSelector("body > *"));
            time("Plural CSS query (findElementsByCssSelector)", 200,
                    () -> document.findElementsByCssSelector("div"));
            time("XPath evaluation (FIRST_ORDERED_NODE)", 200,
                    () -> document.evaluate("//body//*[1]", XPathResultType.FIRST_ORDERED_NODE));
            time("XPath evaluation (ORDERED_NODE_SNAPSHOT)", 200,
                    () -> document.evaluate("//*", XPathResultType.ORDERED_NODE_SNAPSHOT));

            long started = System.nanoTime();
            List<Node> all = new ArrayList<>();
            walk(root, all);
            long millis = (System.nanoTime() - started) / 1_000_000;
            System.out.printf("Full tree traversal: %d nodes, %d ms, avg %.0f us/node%n",
                    all.size(), millis, millis * 1000.0 / Math.max(1, all.size()));
        }
    }

    private static void walk(Node node, List<Node> collected) {
        collected.add(node);
        for (Node child : node.children()) {
            walk(child, collected);
        }
    }

    private static void time(String what, int times, Runnable action) {
        for (int i = 0; i < 20; i++) {
            action.run();
        }
        long started = System.nanoTime();
        for (int i = 0; i < times; i++) {
            action.run();
        }
        long micros = (System.nanoTime() - started) / 1000 / times;
        System.out.println(what + ": " + micros + " us");
    }

    private DomBench() {
    }
}
