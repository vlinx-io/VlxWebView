package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.frame.Frame;
import io.vlinx.webview.js.JsObject;
import io.vlinx.webview.js.JsPromise;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * JsObject.frame() on a real page with a same-origin (srcdoc) and a cross-origin (data:) iframe:
 * objects returned by a frame's script, objects derived from them and Promise results belong to that frame.
 */
public final class JsObjectFrameAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static Object eval(Frame frame, String code) throws Exception {
        return frame.executeJavaScriptAsync(code).get(15, TimeUnit.SECONDS);
    }

    private static boolean deadSoon(JsObject object) throws InterruptedException {
        for (int i = 0; i < 50; i++) {
            try {
                object.property("gen");
                object.property("alive");
            } catch (RuntimeException expected) {
                return true;
            }
            Thread.sleep(100);
        }
        return false;
    }

    private static Frame childNamed(List<Frame> children, String name) throws Exception {
        for (Frame child : children) {
            if (name.equals(child.nameAsync().get(5, TimeUnit.SECONDS))) return child;
        }
        throw new AssertionError("no child frame named " + name);
    }

    private static void checkFrameOwnership(Frame main, Frame child, String label) throws Exception {
        try (JsObject object = (JsObject) eval(child, "({who: '" + label + "', nested: {deep: 1}})")) {
            check(label + " script object belongs to child", object.frame().equals(child));
            check(label + " script object is not main", !object.frame().isMainFrame()
                    && !object.frame().equals(main));
            check(label + " frame id matches", object.frame().frameId().equals(child.frameId()));
            check(label + " op on child object reaches child context",
                    label.equals(object.property("who").orElseThrow()));
            JsObject nested = object.<JsObject>property("nested").orElseThrow();
            check(label + " derived property object belongs to child", nested.frame().equals(child));
            nested.close();
            JsObject window = object.call("constructor");
            System.out.println("OBSERVED " + label + " constructor result type=" + window.typeName());
            check(label + " derived call result belongs to child", window.frame().equals(child));
            window.close();
        }
        try (JsPromise promise = (JsPromise) eval(child, "Promise.resolve({p: '" + label + "'})")) {
            check(label + " promise belongs to child", promise.frame().equals(child));
            CompletableFuture<Object> settled = new CompletableFuture<>();
            JsPromise chained = promise.then(args -> {
                settled.complete(args[0]);
                return null;
            });
            Object value = settled.get(15, TimeUnit.SECONDS);
            check(label + " promise value is an object", value instanceof JsObject);
            JsObject resolved = (JsObject) value;
            check(label + " promise value belongs to child", resolved.frame().equals(child));
            check(label + " promise value readable", label.equals(resolved.property("p").orElseThrow()));
            chained.close();
        }
    }

    public static void main(String[] args) throws Exception {
        Path host = BrowserOptions.defaultHostExecutable();
        if (host == null) {
            System.err.println("set -Dvlxwebview.host=<path>");
            System.exit(2);
        }
        Path work = Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-jsobject-frame");
        Files.createDirectories(work);
        Path page = work.resolve("page.html");
        Files.writeString(page, """
                <!doctype html><meta charset="utf-8"><title>frames</title>
                <iframe name="same" srcdoc="<p>same-origin child</p>"></iframe>
                <iframe name="cross" src="data:text/html,<p>cross-origin child</p>"></iframe>
                """, StandardCharsets.UTF_8);

        CompletableFuture<Void> loaded = new CompletableFuture<>();
        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(host)
                .url(page.toUri().toString())
                .size(800, 600)
                .listener(event -> {
                    if (event instanceof BrowserEvent.LoadFinished) loaded.complete(null);
                })
                .build());
        try {
            loaded.get(30, TimeUnit.SECONDS);
            Frame main = browser.mainFrame().orElseThrow();
            List<Frame> children = List.of();
            for (int i = 0; i < 50 && children.size() < 2; i++) {
                Thread.sleep(100);
                children = main.childrenAsync().get(5, TimeUnit.SECONDS);
            }
            check("two child frames", children.size() == 2);
            Frame same = childNamed(children, "same");
            Frame cross = childNamed(children, "cross");
            check("children re-listed compare equal", main.childrenAsync().get(5, TimeUnit.SECONDS).contains(same));

            try (JsObject mainObject = (JsObject) eval(main, "({who: 'main'})")) {
                check("main script object belongs to main", mainObject.frame().isMainFrame()
                        && mainObject.frame().equals(main));
                try (JsObject derived = mainObject.call("valueOf")) {
                    check("main derived object belongs to main", derived.frame().equals(main));
                }
            }
            try (JsObject window = browser.window().get(15, TimeUnit.SECONDS)) {
                check("browser.window() belongs to main", window.frame().equals(main));
            }

            checkFrameOwnership(main, same, "same-origin");
            checkFrameOwnership(main, cross, "cross-origin");

            // Child-only navigation: the child's old objects die, the parent's stay usable,
            // and objects from the child's new document still belong to the same child frame.
            JsObject parentObject = (JsObject) eval(main, "window.keep = {alive: 'parent'}; keep");
            JsObject oldChild = (JsObject) eval(same, "window.old = {gen: 1}; old");
            same.loadUrlAsync("data:text/html,<p>second child document</p>").get(10, TimeUnit.SECONDS);
            boolean oldDead = false;
            for (int i = 0; i < 50 && !oldDead; i++) {
                Thread.sleep(100);
                try {
                    oldChild.property("gen");
                } catch (RuntimeException expected) {
                    System.out.println("OBSERVED old child object after child navigation: "
                            + expected.getClass().getSimpleName());
                    oldDead = true;
                }
            }
            check("old child object invalid after child-only navigation", oldDead);
            check("parent object still usable", "parent".equals(parentObject.property("alive").orElseThrow()));
            // A cross-origin navigation may swap the engine frame (new identifier); re-resolve by name.
            Frame current = childNamed(main.childrenAsync().get(5, TimeUnit.SECONDS), "same");
            System.out.println("OBSERVED child frame id after cross-origin navigation: "
                    + (current.equals(same) ? "unchanged" : "replaced"));
            try (JsObject fresh = (JsObject) eval(current, "({gen: 2})")) {
                check("new child document object belongs to current child frame", fresh.frame().equals(current));
                check("new child document object is not main", !fresh.frame().isMainFrame());
                Object gen = fresh.property("gen").orElseThrow();
                System.out.println("OBSERVED gen value " + gen + " (" + gen.getClass().getSimpleName() + ")");
                check("new child document object readable", gen instanceof Number number && number.intValue() == 2);
            }
            parentObject.close();

            // Child removal: objects from the removed child die; parent objects keep working.
            JsObject crossObject = (JsObject) eval(cross, "({gen: 'cross'})");
            JsObject parentAgain = (JsObject) eval(main, "({alive: 'parent-2'})");
            eval(main, "document.querySelector('iframe[name=cross]').remove(); void 0");
            check("removed child object invalid", deadSoon(crossObject));
            check("parent object usable after child removal",
                    "parent-2".equals(parentAgain.property("alive").orElseThrow()));

            // Parent navigation: objects from the remaining child die together with the old page.
            Frame child = childNamed(main.childrenAsync().get(5, TimeUnit.SECONDS), "same");
            JsObject childObject = (JsObject) eval(child, "({gen: 'before-parent-navigation'})");
            browser.navigate("about:blank").get(10, TimeUnit.SECONDS);
            check("child object invalid after parent navigation", deadSoon(childObject));
            check("parent object invalid after parent navigation", deadSoon(parentAgain));
            check("old frames still report their owner after invalidation", childObject.frame().equals(child));
        } finally {
            browser.close();
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
