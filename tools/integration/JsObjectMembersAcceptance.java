package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.ObjectClosedException;
import io.vlinx.webview.frame.Frame;
import io.vlinx.webview.js.JsArray;
import io.vlinx.webview.js.JsObject;
import io.vlinx.webview.js.JsSymbol;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** JsObject property enumeration, lookup, removal, cross-frame symbols and close on a real page. */
public final class JsObjectMembersAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean throwsType(Class<? extends RuntimeException> type, Runnable action) {
        try { action.run(); return false; }
        catch (RuntimeException e) {
            if (!type.isInstance(e)) System.out.println("OBSERVED unexpected " + e);
            return type.isInstance(e);
        }
    }

    private static boolean unsupported(Runnable action) {
        try { action.run(); return false; }
        catch (UnsupportedOperationException expected) { return true; }
    }

    private static Object eval(Frame frame, String code) throws Exception {
        return frame.executeJavaScriptAsync(code).get(15, TimeUnit.SECONDS);
    }

    public static void main(String[] args) throws Exception {
        Path page = Files.createDirectories(Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-jsobject-members"))
                .resolve("page.html");
        Files.writeString(page, "<!doctype html><title>members</title><iframe name=\"child\" srcdoc=\"<p>c</p>\"></iframe>");
        CompletableFuture<Void> loaded = new CompletableFuture<>();
        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url(page.toUri().toString()).size(400, 300)
                .listener(event -> { if (event instanceof BrowserEvent.LoadFinished) loaded.complete(null); })
                .build());
        try {
            loaded.get(30, TimeUnit.SECONDS);
            Frame frame = browser.mainFrame().orElseThrow();
            JsObject o = (JsObject) eval(frame, """
                    window.sym = Symbol('k'); window.sym2 = Symbol('other');
                    var proto = {inherited: 1};
                    window.o = Object.create(proto);
                    o.a = 1; o.b = 'two'; o.n = null; o.u = undefined; o.big = 7n; o.s = Symbol('v'); o.child = {x: 1};
                    Object.defineProperty(o, 'hidden', {value: 3, enumerable: false, configurable: true});
                    Object.defineProperty(o, 'fixed', {value: 4, configurable: false});
                    o[sym] = 'symval';
                    o""");

            List<String> names = o.propertyNames();
            check("propertyNames = for-in order incl. prototype, excl. non-enumerable",
                    names.equals(List.of("a", "b", "n", "u", "big", "s", "child", "inherited")));
            check("propertyNames immutable", unsupported(() -> names.add("x")));
            List<String> own = o.ownPropertyNames();
            check("ownPropertyNames incl. non-enumerable, excl. prototype and symbols",
                    own.containsAll(List.of("a", "hidden", "fixed")) && !own.contains("inherited") && own.size() == 9);
            check("ownPropertyNames immutable", unsupported(() -> own.clear()));
            List<JsSymbol> symbols = o.ownPropertySymbols();
            check("ownPropertySymbols lists the symbol key", symbols.size() == 1
                    && symbols.get(0).description().orElse("").equals("k"));
            check("ownPropertySymbols immutable", unsupported(() -> symbols.clear()));
            check("empty object has no names", ((JsObject) eval(frame, "({})")).propertyNames().isEmpty());

            check("hasProperty own enumerable", o.hasProperty("a"));
            check("hasProperty inherited enumerable", o.hasProperty("inherited"));
            check("hasProperty false for non-enumerable", !o.hasProperty("hidden"));
            check("hasProperty false for missing", !o.hasProperty("missing"));
            check("hasProperty blank name IAE", throwsType(IllegalArgumentException.class, () -> o.hasProperty(" ")));
            check("hasProperty empty name IAE", throwsType(IllegalArgumentException.class, () -> o.hasProperty("")));
            JsSymbol sym = (JsSymbol) eval(frame, "Object(sym)");
            JsSymbol sym2 = (JsSymbol) eval(frame, "Object(sym2)");
            check("hasProperty(symbol) true / false", o.hasProperty(sym) && !o.hasProperty(sym2));

            check("property Number -> Double", Optional.of(1.0).equals(o.property("a")));
            check("property String", Optional.of("two").equals(o.property("b")));
            check("property null -> empty", o.property("n").isEmpty());
            check("property undefined -> empty", o.property("u").isEmpty());
            check("property missing -> empty", o.property("missing").isEmpty());
            check("property BigInt -> BigInteger", Optional.of(BigInteger.valueOf(7)).equals(o.property("big")));
            check("property Symbol -> JsSymbol", o.property("s").orElse(null) instanceof JsSymbol);
            check("property Object -> JsObject", o.property("child").orElse(null) instanceof JsObject);
            check("property inherited", Optional.of(1.0).equals(o.property("inherited")));
            check("property blank name IAE", throwsType(IllegalArgumentException.class, () -> o.property("  ")));
            check("property(symbol)", Optional.of("symval").equals(o.property(sym)));
            check("property(missing symbol) -> empty", o.property(sym2).isEmpty());

            check("removeProperty existing true", o.removeProperty("b") && Boolean.FALSE.equals(eval(frame, "'b' in o")));
            check("removeProperty non-configurable false", !o.removeProperty("fixed")
                    && Boolean.TRUE.equals(eval(frame, "'fixed' in o")));
            check("removeProperty blank IAE", throwsType(IllegalArgumentException.class, () -> o.removeProperty(" ")));
            check("removeProperty(symbol) true", o.removeProperty(sym) && Boolean.FALSE.equals(eval(frame, "sym in o")));

            // A symbol from another frame is rejected.
            Frame child = frame.childrenAsync().get(5, TimeUnit.SECONDS).get(0);
            JsSymbol foreign = (JsSymbol) eval(child, "Object(Symbol('f'))");
            check("hasProperty(symbol from another frame) IAE",
                    throwsType(IllegalArgumentException.class, () -> o.hasProperty(foreign)));
            check("property(symbol from another frame) IAE",
                    throwsType(IllegalArgumentException.class, () -> o.property(foreign)));
            check("removeProperty(symbol from another frame) IAE",
                    throwsType(IllegalArgumentException.class, () -> o.removeProperty(foreign)));

            // close(): the handle is released; further use throws ObjectClosedException; closing twice is fine.
            JsObject target = (JsObject) eval(frame, "o.child");
            target.close();
            check("isClosed after close", target.isClosed());
            check("use after close throws ObjectClosedException",
                    throwsType(ObjectClosedException.class, () -> target.property("x")));
            target.close();
            check("close twice is harmless", target.isClosed());
            check("object still reachable again from JS after close",
                    ((JsObject) eval(frame, "o.child")).property("x").equals(Optional.of(1.0)));
            sym.close();
            check("closed symbol argument throws ObjectClosedException",
                    throwsType(ObjectClosedException.class, () -> o.hasProperty(sym)));
            JsArray survivors = (JsArray) eval(frame, "[o]");
            browser.navigate(page.toUri().toString() + "?next").get(10, TimeUnit.SECONDS);
            Thread.sleep(1000);
            check("objects are closed by navigation", o.isClosed() && survivors.isClosed()
                    && throwsType(ObjectClosedException.class, () -> o.propertyNames()));
        } finally {
            browser.close();
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
