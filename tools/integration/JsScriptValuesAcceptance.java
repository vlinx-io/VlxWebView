package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.JsException;
import io.vlinx.webview.ObjectClosedException;
import io.vlinx.webview.frame.Frame;
import io.vlinx.webview.js.Json;
import io.vlinx.webview.js.JsArray;
import io.vlinx.webview.js.JsArrayBuffer;
import io.vlinx.webview.js.JsFunction;
import io.vlinx.webview.js.JsObject;
import io.vlinx.webview.js.JsPromise;
import io.vlinx.webview.js.JsSymbol;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Json, JsArrayBuffer, JsSymbol, JsFunction and JsPromise on a real page. */
public final class JsScriptValuesAcceptance {
    private static int checks;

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

    private static void json(Frame frame) throws Exception {
        Json json = frame.json();
        check("parse number -> Double", Double.valueOf(42).equals(json.parse("42")));
        check("parse string", "s".equals(json.parse("\"s\"")));
        check("parse boolean", Boolean.TRUE.equals(json.parse("true")));
        check("parse null -> null", json.parse("null") == null);
        Object obj = json.parse("{\"a\": 1, \"b\": [1, 2]}");
        check("parse object -> JsObject", obj instanceof JsObject o && Optional.of(1.0).equals(o.property("a")));
        check("parse array -> JsArray", json.parse("[1, 2]") instanceof JsArray a && a.length() == 2);
        check("parse invalid -> JsException", throwsType(JsException.class, () -> json.parse("{bad")));
        check("parse empty -> IAE", throwsType(IllegalArgumentException.class, () -> json.parse("")));
        check("parse blank -> IAE", throwsType(IllegalArgumentException.class, () -> json.parse("  ")));
        JsObject value = (JsObject) eval(frame, "({x: 1, y: 'z', n: null})");
        check("stringify object", "{\"x\":1,\"y\":\"z\",\"n\":null}".equals(json.stringify(value)));
        JsObject circular = (JsObject) eval(frame, "var c = {}; c.self = c; c");
        check("stringify circular -> JsException", throwsType(JsException.class, () -> json.stringify(circular)));
    }

    private static void arrayBuffer(Frame frame) throws Exception {
        JsArrayBuffer buffer = (JsArrayBuffer) eval(frame, "new Uint8Array([1, 2, 250, 0]).buffer");
        check("ArrayBuffer length", buffer.length() == 4);
        check("ArrayBuffer bytes", Arrays.equals(buffer.bytes(), new byte[] {1, 2, (byte) 250, 0}));
        JsArrayBuffer empty = (JsArrayBuffer) eval(frame, "new ArrayBuffer(0)");
        check("empty ArrayBuffer", empty.length() == 0 && empty.bytes().length == 0);
        JsArrayBuffer big = (JsArrayBuffer) eval(frame, "var u = new Uint8Array(1 << 20); for (var i = 0; i < u.length; i++) u[i] = i & 255; u.buffer");
        byte[] bytes = big.bytes();
        boolean pattern = bytes.length == (1 << 20);
        for (int i = 0; pattern && i < bytes.length; i += 4099) pattern = (bytes[i] & 0xFF) == (i & 255);
        check("1 MiB ArrayBuffer round trip", big.length() == (1 << 20) && pattern);
        buffer.close();
        check("closed ArrayBuffer -> ObjectClosedException", throwsType(ObjectClosedException.class, buffer::bytes)
                && throwsType(ObjectClosedException.class, buffer::length));
    }

    private static void symbols(Frame frame) throws Exception {
        check("symbol description", Optional.of("d").equals(((JsSymbol) eval(frame, "Object(Symbol('d'))")).description()));
        check("symbol without description -> empty", ((JsSymbol) eval(frame, "Object(Symbol())")).description().isEmpty());
        check("symbol with empty description", Optional.of("").equals(((JsSymbol) eval(frame, "Object(Symbol(''))")).description()));
    }

    private static void functions(Browser browser, Frame frame) throws Exception {
        JsFunction add = (JsFunction) eval(frame, "(function (a, b) { return a + b; })");
        check("invoke as global function", Double.valueOf(5).equals(add.invoke(null, 2.0, 3.0)));
        JsFunction self = (JsFunction) eval(frame, "(function () { return this === window; })");
        check("null this -> global object", Boolean.TRUE.equals(self.invoke(null)));
        JsObject target = (JsObject) eval(frame, "({v: 7})");
        JsFunction readV = (JsFunction) eval(frame, "(function () { return this.v; })");
        check("invoke with this object", Double.valueOf(7).equals(readV.invoke(target)));
        JsFunction thrower = (JsFunction) eval(frame, "(function () { throw new Error('boom'); })");
        check("thrown error -> JsException", throwsType(JsException.class, () -> thrower.invoke(null)));
        check("unsupported argument -> IAE", throwsType(IllegalArgumentException.class, () -> add.invoke(null, new Object())));
        check("invokeAsync result", Double.valueOf(9).equals(add.invokeAsync(null, 4.0, 5.0).get(10, TimeUnit.SECONDS)));
        CompletableFuture<Object> failed = thrower.invokeAsync(null);
        try {
            failed.get(10, TimeUnit.SECONDS);
            throw new AssertionError("expected failure");
        } catch (java.util.concurrent.ExecutionException e) {
            check("invokeAsync thrown error completes with JsException", e.getCause() instanceof JsException);
        }
        check("invokeAsync unsupported argument throws IAE immediately",
                throwsType(IllegalArgumentException.class, () -> add.invokeAsync(null, new Object())));
        JsFunction closed = (JsFunction) eval(frame, "(function () {})");
        closed.close();
        check("invoke closed function -> ObjectClosedException", throwsType(ObjectClosedException.class, () -> closed.invoke(null)));
        check("invokeAsync closed function -> ObjectClosedException",
                throwsType(ObjectClosedException.class, () -> closed.invokeAsync(null)));
    }

    private static void promises(Frame frame) throws Exception {
        JsPromise resolved = (JsPromise) eval(frame, "Promise.resolve(3)");
        CompletableFuture<Object> got = new CompletableFuture<>();
        JsPromise derived = resolved.then(args -> { got.complete(args[0]); return 10.0; });
        check("then on a settled promise calls the handler", Double.valueOf(3).equals(got.get(10, TimeUnit.SECONDS)));
        check("then returns a new promise", derived != null && derived.id() != resolved.id());
        CompletableFuture<Object> chained = new CompletableFuture<>();
        derived.then(args -> { chained.complete(args[0]); return null; });
        check("handler return value becomes the derived result", Double.valueOf(10).equals(chained.get(10, TimeUnit.SECONDS)));

        JsPromise rejected = (JsPromise) eval(frame, "Promise.reject(new Error('no'))");
        CompletableFuture<Object> caught = new CompletableFuture<>();
        rejected.catchError(args -> { caught.complete(args[0]); return null; });
        Object reason = caught.get(10, TimeUnit.SECONDS);
        check("catchError receives the rejection reason", reason instanceof JsObject r
                && Optional.of("no").equals(r.property("message")));
        CompletableFuture<String> which = new CompletableFuture<>();
        ((JsPromise) eval(frame, "Promise.reject('x')")).then(a -> { which.complete("fulfilled"); return null; },
                a -> { which.complete("rejected:" + a[0]); return null; });
        check("then(onFulfilled, onRejected) routes rejection", "rejected:x".equals(which.get(10, TimeUnit.SECONDS)));

        AtomicInteger finallyCalls = new AtomicInteger();
        CompletableFuture<Object> afterFinally = new CompletableFuture<>();
        ((JsPromise) eval(frame, "Promise.resolve('kept')")).finallyExecute(a -> { finallyCalls.incrementAndGet(); return null; })
                .then(a -> { afterFinally.complete(a[0]); return null; });
        check("finallyExecute runs and keeps the fulfilled value", "kept".equals(afterFinally.get(10, TimeUnit.SECONDS))
                && finallyCalls.get() == 1);
        CompletableFuture<Object> finallyOnReject = new CompletableFuture<>();
        ((JsPromise) eval(frame, "Promise.reject('r')")).finallyExecute(a -> { finallyOnReject.complete("ran"); return null; });
        check("finallyExecute runs on rejection", "ran".equals(finallyOnReject.get(10, TimeUnit.SECONDS)));

        JsPromise later = (JsPromise) eval(frame, "new Promise(r => setTimeout(() => r('late'), 300))");
        CompletableFuture<Object> lateValue = new CompletableFuture<>();
        later.then(a -> { lateValue.complete(a[0]); return null; });
        check("then on a pending promise fires when it settles", "late".equals(lateValue.get(10, TimeUnit.SECONDS)));

        JsPromise disposed = (JsPromise) eval(frame, "Promise.resolve(1)");
        disposed.close();
        check("then on a closed promise -> ObjectClosedException",
                throwsType(ObjectClosedException.class, () -> disposed.then(a -> null)));
    }

    private static void closeCancelsAsync(Path page) throws Exception {
        CompletableFuture<Void> loaded = new CompletableFuture<>();
        Browser browser = Browser.launch(BrowserOptions.builder().hostExecutable(BrowserOptions.defaultHostExecutable())
                .url(page.toUri().toString()).size(300, 200)
                .listener(e -> { if (e instanceof BrowserEvent.LoadFinished) loaded.complete(null); }).build());
        loaded.get(30, TimeUnit.SECONDS);
        Frame frame = browser.mainFrame().orElseThrow();
        JsFunction slow = (JsFunction) eval(frame, "(function () { var t = Date.now(); while (Date.now() - t < 3000) {} return 1; })");
        CompletableFuture<Object> pending = slow.invokeAsync(null);
        Thread.sleep(300);
        browser.close();
        try {
            pending.get(15, TimeUnit.SECONDS);
        } catch (Exception ignored) {
        }
        check("invokeAsync future is cancelled when the browser closes", pending.isCancelled());
    }

    public static void main(String[] args) throws Exception {
        Path page = Files.createDirectories(Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-js-script-values"))
                .resolve("page.html");
        Files.writeString(page, "<!doctype html><title>values</title>");
        CompletableFuture<Void> loaded = new CompletableFuture<>();
        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url(page.toUri().toString()).size(400, 300)
                .listener(event -> { if (event instanceof BrowserEvent.LoadFinished) loaded.complete(null); })
                .build());
        try {
            loaded.get(30, TimeUnit.SECONDS);
            Frame frame = browser.mainFrame().orElseThrow();
            json(frame);
            arrayBuffer(frame);
            symbols(frame);
            functions(browser, frame);
            promises(frame);
        } finally {
            browser.close();
        }
        closeCancelsAsync(page);
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
