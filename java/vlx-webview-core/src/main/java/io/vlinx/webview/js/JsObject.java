package io.vlinx.webview.js;

import io.vlinx.webview.JsException;
import io.vlinx.webview.frame.Frame;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * A handle to a JavaScript object living in the renderer process of a page. The object itself
 * stays in the renderer; reading properties or invoking methods performs a round-trip across
 * process boundaries.
 *
 * <p><b>Methods are synchronous</b>, just like DOM {@code Node} operations:
 * {@code object.property("x")} returns the value directly at the cost of one round-trip per call.
 * Synchronous methods must not be called on the Browser event thread (because that thread is
 * responsible for reading incoming responses); use the {@code *Async} variants or switch threads
 * in that context.
 *
 * <p>Value mapping: numbers map to {@link Integer} or {@link Double}, strings to {@link String},
 * booleans to {@link Boolean}, {@code null} and {@code undefined} to {@code null}, and objects map
 * by runtime type to {@link JsArray}, {@link JsFunction}, {@link JsPromise}, {@link JsMap},
 * {@link JsSet}, {@link JsArrayBuffer}, {@link JsSymbol}, or {@link JsObject} itself.
 *
 * <p>When a page navigates, its V8 context is recreated and all handles from the previous page are
 * invalidated; subsequent operations throw {@link JsException} or {@link io.vlinx.webview.ObjectClosedException}.
 * Call {@link #close()} when finished with a handle so the renderer can release the underlying reference.
 */
public class JsObject implements AutoCloseable {

    /** Maximum wait time for a single round-trip before failing, preventing indefinite hangs on blocked scripts. */
    static final long TIMEOUT_SECONDS = 30;

    final JsTransport transport;
    private final long id;
    private final String typeName;
    private final String json;
    private volatile boolean closed;
    /** Host identifier of the owning frame (empty string for the main frame); retained after invalidation for {@link #frame()}. */
    volatile String frameId = "";

    JsObject(JsTransport transport, long id, String typeName, String json) {
        this.transport = transport;
        this.id = id;
        this.typeName = typeName;
        this.json = json;
    }

    /** Handle identifier for diagnostics. */
    public long id() {
        return id;
    }

    /** JavaScript type name in the page: Object, Array, Function, Promise, Map, Set, Date, ArrayBuffer, Symbol, etc. */
    public String typeName() {
        return typeName;
    }

    /**
     * JSON snapshot captured when this handle was first returned. <b>This is a point-in-time snapshot</b>
     * and does not update if the object mutates later; functions, symbols, and objects with circular
     * references have an empty snapshot string.
     */
    public String json() {
        return json;
    }

    /**
     * Returns the frame to which this object belongs: the frame in which the script producing it
     * was executed, or the same frame as the parent object from which it was retrieved. Objects
     * passed from JavaScript into Java callbacks belong to the main frame.
     */
    public Frame frame() {
        return transport.frameOf(frameId);
    }

    /** Returns all enumerable property names, including inherited ones along the prototype chain (as visited by {@code for...in}). */
    public List<String> propertyNames() {
        return JsObjects.names(await(op(JsObjects.OP_PROPERTY_NAMES, "")));
    }

    /** Returns own string property names, including non-enumerable properties, excluding prototype properties and Symbol keys. */
    public List<String> ownPropertyNames() {
        return JsObjects.names(await(op(JsObjects.OP_APPLY,
                "(function (o) { return JSON.stringify(Object.getOwnPropertyNames(o)); })")));
    }

    /**
     * Returns own Symbol keys. Each Symbol is boxed via {@code Object(sym)} in the page before
     * crossing the bridge; see {@link JsSymbol} for details.
     */
    @SuppressWarnings("unchecked")
    public List<JsSymbol> ownPropertySymbols() {
        Object array = await(op(JsObjects.OP_APPLY,
                "(function (o) { return Object.getOwnPropertySymbols(o).map(Object); })"));
        if (array instanceof JsArray symbols) {
            try {
                return List.copyOf((List<JsSymbol>) (List<?>) symbols.toList());
            } finally {
                symbols.close();
            }
        }
        return List.of();
    }

    public boolean hasProperty(String name) {
        requireName(name);
        return Boolean.TRUE.equals(await(op(JsObjects.OP_APPLY,
                "(function (o, n) { for (var k in o) { if (k === n) return true; } return false; })", name)));
    }

    public boolean hasProperty(JsSymbol symbol) {
        return Boolean.TRUE.equals(await(op(JsObjects.OP_APPLY,
                "(function (o, s) { return s in o; })", symbol)));
    }

    /** Reads a property value, returning empty if the property does not exist or is {@code undefined} / {@code null}. */
    @SuppressWarnings("unchecked")
    public <T> Optional<T> property(String name) {
        requireName(name);
        return Optional.ofNullable((T) JsConversion.single(await(op(JsObjects.OP_APPLY,
                "(function (o, n) { var v = o[n]; return " + JsConversion.BOX + "; })", name))));
    }

    /** Reads a Symbol-keyed property value, returning empty if the property does not exist or is {@code undefined} / {@code null}. */
    @SuppressWarnings("unchecked")
    public <T> Optional<T> property(JsSymbol symbol) {
        return Optional.ofNullable((T) JsConversion.single(await(op(JsObjects.OP_APPLY,
                "(function (o, s) { var v = o[s]; return " + JsConversion.BOX + "; })", symbol))));
    }

    /** Non-blocking counterpart to {@link #property(String)}. */
    public CompletableFuture<Object> propertyAsync(String name) {
        requireName(name);
        return opAsync(JsObjects.OP_GET_PROPERTY, name);
    }

    /**
     * Sets a property on this object. Supported values include primitives, {@link java.math.BigInteger}
     * (converted to {@code BigInt}), {@code byte[]} (converted to {@code ArrayBuffer}), other
     * {@link JsObject} handles, {@link CompletableFuture} (converted to {@code Promise}),
     * {@code List}/{@code Set}/{@code Map} (deep-copied to {@code Array}/{@code Set}/{@code Map}
     * when not registered for proxy access), or Java objects exposed via {@link JsAccessible}
     * (wrapped as proxies in the page).
     */
    public boolean putProperty(String name, Object value) {
        requireName(name);
        return Boolean.TRUE.equals(await(op(JsObjects.OP_APPLY,
                "(function (o, n, v, vb) { return Reflect.set(o, n, vb ? BigInt(v) : v); })",
                name, JsConversion.wire(value), JsConversion.big(value))));
    }

    /** Sets a Symbol-keyed property using the same conversion rules as {@link #putProperty(String, Object)}. Symbol properties are non-enumerable. */
    public boolean putProperty(JsSymbol symbol, Object value) {
        return Boolean.TRUE.equals(await(op(JsObjects.OP_APPLY,
                "(function (o, s, v, vb) { return Reflect.set(o, s, vb ? BigInt(v) : v); })",
                symbol, JsConversion.wire(value), JsConversion.big(value))));
    }

    public boolean removeProperty(String name) {
        requireName(name);
        return Boolean.TRUE.equals(await(op(JsObjects.OP_DELETE_PROPERTY, name)));
    }

    public boolean removeProperty(JsSymbol symbol) {
        return Boolean.TRUE.equals(await(op(JsObjects.OP_APPLY,
                "(function (o, s) { return delete o[s]; })", symbol)));
    }

    /** Invokes a method on this object with {@code this} bound to this object. */
    @SuppressWarnings("unchecked")
    public <T> T call(String methodName, Object... args) {
        requireName(methodName);
        return (T) await(op(JsObjects.OP_CALL_METHOD, methodName, args));
    }

    /** Non-blocking counterpart to {@link #call(String, Object...)}. */
    public CompletableFuture<Object> callAsync(String methodName, Object... args) {
        requireName(methodName);
        return opAsync(JsObjects.OP_CALL_METHOD, methodName, args);
    }

    /**
     * Applies a JavaScript function expression to this object: {@code source} must evaluate to a
     * function whose first argument receives this object followed by {@code args}, and its return
     * value is converted back using the standard value mapping. This provides an escape hatch for
     * arbitrary in-page operations without requiring dedicated bridge opcodes.
     *
     * <pre>{@code
     * long size = map.apply("(function (m) { return m.size; })");
     * }</pre>
     */
    @SuppressWarnings("unchecked")
    public <T> T apply(String source, Object... args) {
        return (T) await(op(JsObjects.OP_APPLY, source, args));
    }

    public CompletableFuture<Object> applyAsync(String source, Object... args) {
        return opAsync(JsObjects.OP_APPLY, source, args);
    }

    /** Returns whether this handle has been closed or invalidated. */
    public boolean isClosed() {
        return closed || !transport.isHandleValid(id);
    }

    /** Releases this handle. Subsequent method calls will throw an exception. Closing is idempotent. */
    @Override
    public void close() {
        if (!closed) {
            closed = true;
            transport.release(id);
        }
    }

    @Override
    public String toString() {
        return json.isEmpty() ? typeName + "#" + id : typeName + "#" + id + " " + json;
    }

    CompletableFuture<Object> op(int op, String name, Object... args) {
        if (transport.isEventThread()) {
            return CompletableFuture.failedFuture(new IllegalStateException(
                    "Cannot perform synchronous JavaScript object operations on the control channel reader thread"));
        }
        return objectOp(op, name, true, args);
    }

    CompletableFuture<Object> opAsync(int op, String name, Object... args) {
        return objectOp(op, name, false, args);
    }

    private CompletableFuture<Object> objectOp(int op, String name, boolean inline, Object... args) {
        if (!isClosed() && !transport.isEventThread()) {
            JsArguments.Prepared prepared;
            try {
                prepared = JsArguments.prepare(this, args);
            } catch (RuntimeException error) {
                return CompletableFuture.failedFuture(error);
            }
            if (prepared != null) {
                CompletableFuture<Object> result = checkedOp(op, name, inline, prepared.args());
                result.whenComplete((value, error) -> prepared.release());
                return result;
            }
        }
        return checkedOp(op, name, inline, args);
    }

    private CompletableFuture<Object> checkedOp(int op, String name, boolean inline, Object... args) {
        if (isClosed()) {
            return CompletableFuture.failedFuture(new io.vlinx.webview.ObjectClosedException(
                    "This " + typeName + " is already closed or invalidated"));
        }
        for (Object argument : args) {
            if (argument instanceof JsObject other) {
                if (other.transport != transport) {
                    return CompletableFuture.failedFuture(new IllegalArgumentException(
                            "JavaScript argument belongs to another browser"));
                }
                if (other.isClosed()) {
                    return CompletableFuture.failedFuture(new io.vlinx.webview.ObjectClosedException(
                            "JavaScript argument " + other.typeName + " is already closed or invalidated"));
                }
                // Objects and Symbols from another page or frame cannot be mixed across contexts.
                if (!other.frameId.equals(frameId)) {
                    return CompletableFuture.failedFuture(new IllegalArgumentException(
                            "JavaScript argument comes from another page or frame"));
                }
            }
        }
        return inline ? transport.objectOpInline(id, op, name, args) : transport.objectOp(id, op, name, args);
    }

    private static void requireName(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("JavaScript member name must not be null or blank");
        }
    }

    /** Blocks synchronously for the result. Rejects calls from the event thread to prevent deadlock. */
    Object await(CompletableFuture<Object> future) {
        if (transport.isEventThread()) {
            throw new IllegalStateException("Cannot invoke synchronous JsObject methods on the Browser event thread: "
                    + "the waiting thread is the same thread responsible for reading responses. "
                    + "Use an *Async method or switch to another thread.");
        }
        try {
            return future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            if (cause instanceof io.vlinx.webview.ObjectClosedException closed) {
                throw closed;
            }
            if (cause instanceof JsException js) {
                throw js;
            }
            if (cause instanceof IllegalArgumentException invalid) throw invalid;
            throw new JsException("JavaScript object operation failed: " + cause.getMessage());
        } catch (TimeoutException e) {
            throw new JsException("Timed out after " + TIMEOUT_SECONDS
                    + " seconds waiting for page response; the page may be blocked by a long-running script");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new JsException("Interrupted while waiting for page response");
        }
    }
}
