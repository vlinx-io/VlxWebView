package io.vlinx.webview.js;

import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Prepares Java arguments before passing them into JavaScript: unproxied {@link List}, {@link Set},
 * and {@link Map} instances are deep-copied into native JavaScript {@code Array}, {@code Set}, and
 * {@code Map} objects inside the target frame, while a {@link CompletableFuture} becomes a JavaScript
 * {@code Promise} that settles when the future completes. Collections explicitly exposed as proxies
 * (via {@link JsAccessible} or {@link JsAccessibleTypes}) are passed by proxy as-is.
 *
 * <p>Within a single call, each distinct Java collection instance is copied at most once, preserving
 * shared references and reference cycles. Temporary handles created during marshaling are closed once
 * the call completes.
 */
final class JsArguments {

    private final JsObject anchor;
    private final Map<Object, JsObject> made = new IdentityHashMap<>();
    private final List<JsObject> temporaries = new ArrayList<>();

    private JsArguments(JsObject anchor) {
        this.anchor = anchor;
    }

    /** Returns converted arguments and a cleanup handle when marshaling is needed, or {@code null} when no conversion is required. */
    static Prepared prepare(JsObject anchor, Object[] args) {
        boolean needed = false;
        for (Object arg : args) needed |= needsCopy(anchor, arg);
        if (!needed) return null;
        JsArguments conversion = new JsArguments(anchor);
        Object[] out = new Object[args.length];
        for (int i = 0; i < args.length; i++) out[i] = conversion.toJs(args[i]);
        return new Prepared(out, conversion.temporaries);
    }

    record Prepared(Object[] args, List<JsObject> temporaries) {
        void release() {
            for (JsObject temporary : temporaries) temporary.close();
        }
    }

    private static boolean needsCopy(JsObject anchor, Object value) {
        return (value instanceof Collection<?> || value instanceof Map<?, ?> || value instanceof CompletableFuture<?>)
                && !anchor.transport.isInjectable(value.getClass());
    }

    private Object toJs(Object value) {
        if (!needsCopy(anchor, value)) return value;
        JsObject existing = made.get(value);
        if (existing != null) return existing;
        if (value instanceof CompletableFuture<?> future) return promise(future);
        JsObject target = anchor.apply(value instanceof List<?> ? "(function () { return []; })"
                : value instanceof Set<?> ? "(function () { return new Set(); })"
                : value instanceof Map<?, ?> ? "(function () { return new Map(); })"
                : "(function () { return []; })");
        made.put(value, target);
        temporaries.add(target);
        if (value instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                Object key = toJs(entry.getKey()), item = toJs(entry.getValue());
                anchor.apply("(function (_, m, k, kb, v, vb) { m.set(kb ? BigInt(k) : k, vb ? BigInt(v) : v); })",
                        target, JsConversion.wire(key), JsConversion.big(key), JsConversion.wire(item), JsConversion.big(item));
            }
        } else {
            String add = value instanceof Set<?> ? "add" : "push";
            for (Object element : (Collection<?>) value) {
                Object item = toJs(element);
                anchor.apply("(function (_, c, v, vb) { c." + add + "(vb ? BigInt(v) : v); })",
                        target, JsConversion.wire(item), JsConversion.big(item));
            }
        }
        return target;
    }

    /** Creates an in-page JavaScript Promise that resolves or rejects when the given Java future completes. */
    private JsObject promise(CompletableFuture<?> future) {
        JsObject promise = anchor.apply("(function () { var r = {}; var p = new Promise(function (a, b) { r.a = a; r.b = b; });"
                + " Object.defineProperty(p, '__vlxSettle', {value: r}); return p; })");
        made.put(future, promise);
        // Settling may require synchronous collection marshaling round-trips, so run it on the common pool off the callback thread.
        future.whenCompleteAsync((result, error) -> {
            try {
                if (promise.isClosed()) return;
                if (error == null) {
                    Prepared prepared = prepare(anchor, new Object[] {result});
                    Object value = prepared == null ? result : prepared.args()[0];
                    try {
                        anchor.apply("(function (_, p, v, vb) { p.__vlxSettle.a(vb ? BigInt(v) : v); })",
                                promise, JsConversion.wire(value), JsConversion.big(value));
                    } finally {
                        if (prepared != null) prepared.release();
                    }
                } else {
                    Throwable cause = error instanceof java.util.concurrent.CompletionException && error.getCause() != null
                            ? error.getCause() : error;
                    anchor.apply("(function (_, p, m) { p.__vlxSettle.b(new Error(m)); })", promise, String.valueOf(cause.getMessage()));
                }
            } catch (RuntimeException ignored) {
                // Page navigated away or browser closed; nothing is awaiting this Promise anymore.
            } finally {
                promise.close();
            }
        });
        return promise;
    }
}
