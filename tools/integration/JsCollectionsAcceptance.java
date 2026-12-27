package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.frame.Frame;
import io.vlinx.webview.js.JsArray;
import io.vlinx.webview.js.JsMap;
import io.vlinx.webview.js.JsObject;
import io.vlinx.webview.js.JsSet;
import io.vlinx.webview.js.JsSymbol;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** JsArray get/set/length, JsMap and JsSet operations and conversions on a real page. */
public final class JsCollectionsAcceptance {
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

    private static void array(Frame frame) throws Exception {
        JsArray a = (JsArray) eval(frame, "window.arr = [1, 2.5, 'x', true, null, 12345678901234567890n, Symbol('s'), [7], {k: 1}]; arr");
        check("length", a.length() == 9);
        check("get Number integer -> Double", Double.valueOf(1.0).equals(a.get(0)));
        check("get Number fraction -> Double", Double.valueOf(2.5).equals(a.get(1)));
        check("get String", "x".equals(a.get(2)));
        check("get Boolean", Boolean.TRUE.equals(a.get(3)));
        check("get null", a.get(4) == null);
        check("get BigInt -> BigInteger", new BigInteger("12345678901234567890").equals(a.get(5)));
        check("get Symbol -> JsSymbol", a.get(6) instanceof JsSymbol);
        Object nested = a.get(7);
        check("get Array -> live JsArray", nested instanceof JsArray inner && inner.length() == 1);
        check("get Object -> JsObject", a.get(8) instanceof JsObject);
        check("get negative IAE", iae(() -> a.get(-1)));
        check("get == length IAE", iae(() -> a.get(9)));
        check("set replaces existing", a.set(0, "first") && "first".equals(eval(frame, "arr[0]")));
        check("set beyond length extends", a.set(11, 3.0) && a.length() == 12);
        check("gap filled with undefined", Boolean.TRUE.equals(eval(frame, "arr[9] === undefined && arr[10] === undefined")));
        check("gap reads back as null", a.get(10) == null);
        check("set BigInteger -> BigInt", a.set(1, new BigInteger("99")) && Boolean.TRUE.equals(eval(frame, "arr[1] === 99n")));
        check("set negative IAE", iae(() -> a.set(-1, "v")));
        check("set at 2^32-1 IAE (not an array index)", iae(() -> a.set(0xffff_ffffL, "v")));
        check("empty array length 0", ((JsArray) eval(frame, "[]")).length() == 0);
    }

    private static void map(Frame frame) throws Exception {
        JsMap m = (JsMap) eval(frame, """
                window.k1 = {id: 1}; window.k2 = {id: 1};
                window.mp = new Map([[1, 'one'], ['s', 2], [k1, 'a'], [k2, 'b'], ['nested', new Map([['x', 1]])],
                    ['set', new Set([1, 2])], ['list', [1, 'y']], ['obj', {o: true}], ['big', 5n], ['nil', null]]);
                mp""");
        check("size", m.size() == 10);
        check("get Number -> Double", Double.valueOf(2.0).equals(m.get("s")));
        check("get missing -> null", m.get("missing") == null);
        check("get with Number key", "one".equals(m.get(1.0)));
        check("get BigInt -> BigInteger", BigInteger.valueOf(5).equals(m.get("big")));
        check("get nested Map stays live JsMap", m.get("nested") instanceof JsMap);
        check("has true/false", m.has("s") && !m.has("missing"));
        JsObject k1 = (JsObject) eval(frame, "k1");
        check("get by JsObject key identity", "a".equals(m.get(k1)));

        Map<Object, Object> converted = m.toMap();
        check("toMap keeps both structurally equal object keys", converted.size() == 10);
        long objectKeys = converted.keySet().stream().filter(k -> k instanceof JsObject).count();
        check("toMap object keys stay JsObject", objectKeys == 2);
        check("toMap Number key -> Double", "one".equals(converted.get(1.0)));
        check("toMap Number value -> Double", Double.valueOf(2.0).equals(converted.get("s")));
        check("toMap nested Map -> Map", converted.get("nested") instanceof Map<?, ?> inner && Double.valueOf(1.0).equals(inner.get("x")));
        check("toMap nested Set -> Set", converted.get("set") instanceof Set<?> s && s.contains(1.0) && s.contains(2.0));
        check("toMap nested Array -> List", converted.get("list") instanceof List<?> l && l.equals(List.of(1.0, "y")));
        check("toMap Object -> live JsObject", converted.get("obj") instanceof JsObject o && Boolean.TRUE.equals(o.property("o").orElse(null)));
        check("toMap BigInt -> BigInteger", BigInteger.valueOf(5).equals(converted.get("big")));
        check("toMap null value kept", converted.containsKey("nil") && converted.get("nil") == null);
        check("toMap unmodifiable", unsupported(() -> converted.put("z", 1)));

        JsMap typed = (JsMap) eval(frame, "new Map([['a', 1], ['b', 2]])");
        Map<String, Double> sd = typed.toMap(String.class, Double.class);
        check("typed toMap", sd.equals(Map.of("a", 1.0, "b", 2.0)));
        check("typed toMap wrong value type IAE", iae(() -> typed.toMap(String.class, String.class)));
        check("typed toMap wrong key type IAE", iae(() -> typed.toMap(Double.class, Double.class)));

        check("set returns this", m.set("added", 3.0) == m);
        m.set(new BigInteger("123456789012345678901"), new BigInteger("42"));
        check("BigInteger key/value become BigInt", Boolean.TRUE.equals(eval(frame, "mp.get(123456789012345678901n) === 42n")));
        check("has/get with BigInteger key", m.has(new BigInteger("123456789012345678901"))
                && BigInteger.valueOf(42).equals(m.get(new BigInteger("123456789012345678901"))));
        check("delete with BigInteger key", m.delete(new BigInteger("123456789012345678901")));
        check("set visible in page", Boolean.TRUE.equals(eval(frame, "mp.get('added') === 3")));
        check("delete existing true", m.delete("added"));
        check("delete missing false", !m.delete("added"));
        m.clear();
        check("clear empties", m.size() == 0 && Boolean.TRUE.equals(eval(frame, "mp.size === 0")));
    }

    private static void set(Frame frame) throws Exception {
        JsSet s = (JsSet) eval(frame, "window.st = new Set([1, 'a', {v: 1}, {v: 1}, [2], 7n]); st");
        check("set size", s.size() == 6);
        check("set has true/false", s.has("a") && s.has(1.0) && !s.has("missing"));
        Set<Object> converted = s.toSet();
        check("toSet keeps structurally equal distinct objects", converted.size() == 6);
        check("toSet Number -> Double", converted.contains(1.0));
        check("toSet Array -> List", converted.contains(List.of(2.0)));
        check("toSet BigInt -> BigInteger", converted.contains(BigInteger.valueOf(7)));
        check("toSet objects stay JsObject", converted.stream().filter(v -> v instanceof JsObject).count() == 2);
        check("toSet unmodifiable", unsupported(() -> converted.add("z")));
        JsSet strings = (JsSet) eval(frame, "new Set(['x', 'y'])");
        check("typed toSet", strings.toSet(String.class).equals(Set.of("x", "y")));
        check("typed toSet wrong type IAE", iae(() -> strings.toSet(Double.class)));
        check("add returns this", s.add("added") == s);
        s.add(new BigInteger("8"));
        check("add BigInteger -> BigInt", Boolean.TRUE.equals(eval(frame, "st.has(8n)")) && s.has(BigInteger.valueOf(8)));
        check("delete BigInteger", s.delete(BigInteger.valueOf(8)));
        check("add visible in page", Boolean.TRUE.equals(eval(frame, "st.has('added')")));
        check("delete existing true", s.delete("added"));
        check("delete missing false", !s.delete("added"));
        s.clear();
        check("clear empties", s.size() == 0 && Boolean.TRUE.equals(eval(frame, "st.size === 0")));
    }

    public static void main(String[] args) throws Exception {
        Path page = Files.createDirectories(Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-js-collections"))
                .resolve("page.html");
        Files.writeString(page, "<!doctype html><title>collections</title>");
        CompletableFuture<Void> loaded = new CompletableFuture<>();
        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url(page.toUri().toString()).size(400, 300)
                .listener(event -> { if (event instanceof BrowserEvent.LoadFinished) loaded.complete(null); })
                .build());
        try {
            loaded.get(30, TimeUnit.SECONDS);
            Frame frame = browser.mainFrame().orElseThrow();
            array(frame);
            map(frame);
            set(frame);
        } finally {
            browser.close();
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
