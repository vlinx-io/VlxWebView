package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.JsException;
import io.vlinx.webview.ObjectClosedException;
import io.vlinx.webview.frame.Frame;
import io.vlinx.webview.js.JsAccessible;
import io.vlinx.webview.js.JsFunction;
import io.vlinx.webview.js.JsObject;
import io.vlinx.webview.js.JsSymbol;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** JsObject.putProperty / call and Java-to-JavaScript argument mapping on a real page. */
public final class JsArgumentsAcceptance {
    private static int checks;

    /** Accessible to the page as a proxy: stays a live view of the Java list. */
    @JsAccessible
    public static final class Counter {
        private int count;
        public int increment() { return ++count; }
    }

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean throwsType(Class<? extends Throwable> type, Runnable action) {
        try { action.run(); return false; }
        catch (RuntimeException e) {
            if (!type.isInstance(e)) System.out.println("OBSERVED unexpected " + e);
            return type.isInstance(e);
        }
    }

    private static Object eval(Frame frame, String code) throws Exception {
        return frame.executeJavaScriptAsync(code).get(15, TimeUnit.SECONDS);
    }

    private static boolean js(Frame frame, String code) throws Exception {
        return Boolean.TRUE.equals(eval(frame, code));
    }

    public static void main(String[] args) throws Exception {
        Path page = Files.createDirectories(Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-js-arguments"))
                .resolve("page.html");
        Files.writeString(page, "<!doctype html><title>args</title><iframe name=\"child\" srcdoc=\"<p>c</p>\"></iframe>");
        CompletableFuture<Void> loaded = new CompletableFuture<>();
        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url(page.toUri().toString()).size(400, 300)
                .listener(event -> { if (event instanceof BrowserEvent.LoadFinished) loaded.complete(null); })
                .build());
        try {
            loaded.get(30, TimeUnit.SECONDS);
            Frame frame = browser.mainFrame().orElseThrow();
            JsObject o = (JsObject) eval(frame, "window.o = {existing: 1, add: function (a, b) { return a + b; },"
                    + " kind: function (v) { return Array.isArray(v) ? 'array' : v instanceof Set ? 'set'"
                    + " : v instanceof Map ? 'map' : v instanceof Promise ? 'promise' : typeof v; },"
                    + " boom: function () { throw new Error('bad'); }}; o");

            // putProperty(String, value) with each mapped Java type.
            check("put Double", o.putProperty("d", 2.5) && js(frame, "o.d === 2.5"));
            check("put String", o.putProperty("s", "x") && js(frame, "o.s === 'x'"));
            check("put Boolean", o.putProperty("b", true) && js(frame, "o.b === true"));
            check("put null", o.putProperty("n", null) && js(frame, "o.n === null"));
            check("put BigInteger -> BigInt", o.putProperty("big", new BigInteger("123456789012345678901"))
                    && js(frame, "o.big === 123456789012345678901n"));
            check("put byte[] -> ArrayBuffer", o.putProperty("buf", new byte[] {1, 2, 3})
                    && js(frame, "o.buf instanceof ArrayBuffer && new Uint8Array(o.buf)[2] === 3"));
            check("put JsObject", o.putProperty("ref", (JsObject) eval(frame, "({r: 1})")) && js(frame, "o.ref.r === 1"));
            check("updates an existing property", o.putProperty("existing", 2.0) && js(frame, "o.existing === 2"));

            List<Object> list = new ArrayList<>(List.of(1.0, "two", new BigInteger("3")));
            list.add(new ArrayList<>(List.of(4.0)));
            check("put List -> Array deep copy", o.putProperty("list", list)
                    && js(frame, "Array.isArray(o.list) && o.list[0] === 1 && o.list[1] === 'two' && o.list[2] === 3n"
                    + " && Array.isArray(o.list[3]) && o.list[3][0] === 4"));
            list.set(0, 99.0);
            check("copy is independent of later Java changes", js(frame, "o.list[0] === 1"));
            eval(frame, "o.list.push('page')");
            check("page changes do not affect the Java list", list.size() == 4);
            Set<Object> set = new LinkedHashSet<>(List.of("a", 2.0));
            check("put Set -> Set", o.putProperty("set", set) && js(frame, "o.set instanceof Set && o.set.has('a') && o.set.has(2)"));
            Map<Object, Object> map = new LinkedHashMap<>();
            map.put("k", List.of("v"));
            map.put(new BigInteger("5"), Map.of("inner", true));
            check("put Map -> Map (nested values converted)", o.putProperty("map", map)
                    && js(frame, "o.map instanceof Map && Array.isArray(o.map.get('k')) && o.map.get(5n).get('inner') === true"));
            List<Object> cyclic = new ArrayList<>();
            cyclic.add(cyclic);
            check("cyclic Java list keeps its cycle", o.putProperty("cyc", cyclic) && js(frame, "o.cyc[0] === o.cyc"));

            CompletableFuture<Object> future = new CompletableFuture<>();
            check("put CompletableFuture -> Promise", o.putProperty("p", future) && js(frame, "o.p instanceof Promise"));
            eval(frame, "window.settled = null; o.p.then(v => settled = v)");
            future.complete(List.of("done"));
            Thread.sleep(500);
            check("Promise fulfils with the converted future value", js(frame, "Array.isArray(settled) && settled[0] === 'done'"));
            CompletableFuture<Object> failing = new CompletableFuture<>();
            o.putProperty("pf", failing);
            eval(frame, "window.rejected = null; o.pf.catch(e => rejected = e.message)");
            failing.completeExceptionally(new IllegalStateException("java side failed"));
            Thread.sleep(500);
            check("Promise rejects when the future fails", "java side failed".equals(eval(frame, "rejected")));

            Counter counter = new Counter();
            check("put JsAccessible object -> proxy", o.putProperty("counter", counter)
                    && js(frame, "typeof o.counter === 'object' && typeof o.counter.increment === 'function'"));
            // Known separate gap: proxy method calls from the page are asynchronous here (JxBrowser: synchronous).
            System.out.println("OBSERVED proxy call result type: " + eval(frame, "typeof o.counter.increment()"));

            check("put blank name IAE", throwsType(IllegalArgumentException.class, () -> o.putProperty(" ", 1.0)));
            Frame child = frame.childrenAsync().get(5, TimeUnit.SECONDS).get(0);
            JsObject foreign = (JsObject) eval(child, "({f: 1})");
            check("put JsObject from another frame IAE",
                    throwsType(IllegalArgumentException.class, () -> o.putProperty("f", foreign)));
            JsSymbol sym = (JsSymbol) eval(frame, "window.ks = Symbol('k'); Object(ks)");
            check("putProperty(symbol) sets a non-enumerable-in-names symbol key",
                    o.putProperty(sym, "sv") && js(frame, "o[ks] === 'sv'") && !o.propertyNames().contains("ks"));
            check("putProperty(symbol) with a List value", o.putProperty(sym, List.of(1.0)) && js(frame, "Array.isArray(o[ks])"));

            // call(methodName, args) uses the same mapping.
            check("call with numbers", Double.valueOf(5).equals(o.call("add", 2.0, 3.0)));
            check("call with a List argument", "array".equals(o.call("kind", List.of(1.0))));
            check("call with a Set argument", "set".equals(o.call("kind", Set.of("x"))));
            check("call with a Map argument", "map".equals(o.call("kind", Map.of("k", 1.0))));
            check("call with a CompletableFuture argument", "promise".equals(o.call("kind", new CompletableFuture<>())));
            check("call thrown error -> JsException", throwsType(JsException.class, () -> o.call("boom")));
            check("call missing method -> JsException", throwsType(JsException.class, () -> o.call("nope")));
            check("call blank name IAE", throwsType(IllegalArgumentException.class, () -> o.call(" ")));
            check("call unsupported argument IAE", throwsType(IllegalArgumentException.class, () -> o.call("kind", new Object())));
            JsFunction kind = (JsFunction) eval(frame, "o.kind");
            check("JsFunction.invoke maps a List argument too", "array".equals(kind.invoke(null, List.of("a"))));
            JsObject closed = (JsObject) eval(frame, "({})");
            closed.close();
            check("put on closed object -> ObjectClosedException",
                    throwsType(ObjectClosedException.class, () -> closed.putProperty("x", List.of(1.0))));
            check("o.existing still readable", Optional.of(2.0).equals(o.property("existing")));
        } finally {
            browser.close();
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
