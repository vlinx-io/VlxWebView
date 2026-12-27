package io.vlinx.webview.integration;

import io.vlinx.webview.ObjectClosedException;
import io.vlinx.webview.frame.Frame;
import io.vlinx.webview.js.JsAccessible;
import io.vlinx.webview.js.JsArray;
import io.vlinx.webview.js.JsFunction;
import io.vlinx.webview.js.JsObject;
import io.vlinx.webview.js.JsSymbol;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** Public rich-value conversion checks on a real frame, including navigation invalidation. */
public final class JsArrayRichValuesAcceptance {
    @JsAccessible public static final class Marker { public String label() { return "owned-marker"; } }
    private static int checks;
    private static void check(String label, boolean ok) {
        if (!ok) throw new AssertionError(label);
        checks++;
        System.out.println("PASS " + label);
    }
    private static Object eval(Frame f, String code) throws Exception {
        return f.executeJavaScriptAsync(code).get(15, TimeUnit.SECONDS);
    }
    private static void immutable(String label, List<?> list) {
        try { list.clear(); } catch (UnsupportedOperationException expected) { check(label, true); return; }
        throw new AssertionError(label);
    }
    private static void incompatible(String label, JsArray array, Class<?> type) {
        try { array.toList(type); } catch (IllegalArgumentException expected) { check(label, true); return; }
        throw new AssertionError(label);
    }
    public static void run(Frame frame) throws Exception {
        BigInteger expected = new BigInteger("900719925474099312345678901234567890");
        try (JsArray big = (JsArray) eval(frame, "[900719925474099312345678901234567890n]")) {
            check("bare BigInt raw exact", expected.equals(big.toList().get(0)));
            check("bare BigInt typed exact", expected.equals(big.toList(BigInteger.class).get(0)));
            immutable("BigInt list immutable", big.toList());
            incompatible("BigInt is not mapped to Double", big, Double.class);
        }
        eval(frame, "window.a9Symbol = Symbol('a9-owned-symbol'); void 0");
        try (JsArray symbols = (JsArray) eval(frame, "[a9Symbol]")) {
            check("bare Symbol raw type", symbols.toList().get(0) instanceof JsSymbol);
            JsSymbol symbol = symbols.toList(JsSymbol.class).get(0);
            try (JsFunction identity = (JsFunction) eval(frame, "(s => s === a9Symbol)")) {
                check("bare Symbol restores identical JS value", Boolean.TRUE.equals(identity.invoke(null, symbol)));
            }
            immutable("Symbol typed list immutable", symbols.toList(JsSymbol.class));
            incompatible("Symbol is not mapped to String", symbols, String.class);
        }
        // Boxed Symbol is recorded separately; no undocumented required Java class is asserted.
        try (JsArray boxed = (JsArray) eval(frame, "[Object(a9Symbol)]")) {
            Object value = boxed.toList().get(0);
            System.out.println("OBSERVED boxed Symbol Java type=" + (value == null ? "null" : value.getClass().getName()));
        }
        Marker marker = new Marker();
        try (JsObject window = (JsObject) eval(frame, "window")) {
            check("public injection accepted", window.putProperty("a9Marker", marker));
        }
        try (JsArray proxies = (JsArray) eval(frame, "[a9Marker]")) {
            check("raw injected object uses original Java identity", proxies.toList().get(0) == marker);
            check("typed injected object uses original Java identity", proxies.toList(Marker.class).get(0) == marker);
            immutable("injected list immutable", proxies.toList());
            incompatible("injected object incompatible typed list", proxies, String.class);
        }
        try (JsArray nested = (JsArray) eval(frame,
                "[[900719925474099312345678901234567890n,a9Symbol,a9Marker],"
                + "new Set([a9Marker]),new Map([[a9Marker,900719925474099312345678901234567890n]])]")) {
            List<Object> values = nested.toList();
            List<?> inner = (List<?>) values.get(0);
            check("nested BigInt exact", expected.equals(inner.get(0)));
            check("nested Symbol maps", inner.get(1) instanceof JsSymbol);
            check("nested proxy original identity", inner.get(2) == marker);
            Set<?> set = (Set<?>) values.get(1);
            check("Set proxy original identity", set.size() == 1 && set.iterator().next() == marker);
            Map<?, ?> map = (Map<?, ?>) values.get(2);
            check("Map proxy key original identity", map.size() == 1 && map.keySet().iterator().next() == marker);
            check("Map BigInt value exact", expected.equals(map.get(marker)));
        }
        System.out.println("CANDIDATE_RESULT passed=" + checks + " failed=0");
    }
    public static void invalidated(JsArray retainedAfterRealNavigationOrClose) {
        try { retainedAfterRealNavigationOrClose.toList(); }
        catch (ObjectClosedException expected) {
            try { retainedAfterRealNavigationOrClose.toList(Object.class); }
            catch (ObjectClosedException alsoExpected) { return; }
        }
        throw new AssertionError("Both public conversion overloads must reject invalid owner context");
    }

    public static void main(String[] args) {
        io.vlinx.webview.Browser browser = null;
        int failures = 0;
        try {
            System.setProperty("vlxwebview.host", args[0]);
            java.nio.file.Path directory = java.nio.file.Files.createDirectory(java.nio.file.Path.of(args[1]));
            java.nio.file.Path page = directory.resolve("index.html");
            java.nio.file.Files.writeString(page, "<!doctype html><meta charset='utf-8'><title>Rich values</title>");
            var loading = new java.util.concurrent.atomic.AtomicReference<>(new java.util.concurrent.CompletableFuture<Void>());
            browser = io.vlinx.webview.Browser.launch(io.vlinx.webview.BrowserOptions.builder()
                    .url(page.toUri().toString()).size(320, 240).listener(event -> {
                        if (event instanceof io.vlinx.webview.BrowserEvent.LoadFinished) loading.get().complete(null);
                    }).build());
            loading.get().get(20, java.util.concurrent.TimeUnit.SECONDS);
            Frame frame = browser.mainFrame().orElseThrow();
            run(frame);
            try (JsArray retained = (JsArray) eval(frame, "[a9Symbol,a9Marker,900719925474099312345678901234567890n]")) {
                loading.set(new java.util.concurrent.CompletableFuture<>());
                browser.navigate("about:blank").get(10, java.util.concurrent.TimeUnit.SECONDS);
                loading.get().get(20, java.util.concurrent.TimeUnit.SECONDS);
                invalidated(retained);
                check("both conversion overloads reject the replaced document", true);
            }
        } catch (Throwable error) {
            failures++;
            error.printStackTrace(System.err);
        } finally {
            if (browser != null) {
                try { browser.close(); }
                catch (Throwable error) { failures++; error.printStackTrace(System.err); }
            }
        }
        System.out.printf("RESULT passed=%d failed=%d%n", checks, failures);
        System.exit(failures == 0 && checks == 20 ? 0 : 1);
    }
}
