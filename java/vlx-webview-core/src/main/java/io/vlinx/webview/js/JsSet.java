package io.vlinx.webview.js;

import io.vlinx.webview.ObjectClosedException;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.Objects;

/** Represents a JavaScript {@code Set} in a page. */
public class JsSet extends JsObject {

    JsSet(JsTransport transport, long id, String typeName, String json) {
        super(transport, id, typeName, json);
    }

    public JsSet add(Object value) {
        apply("(function (s, v, vb) { s.add(vb ? BigInt(v) : v); return true; })",
                JsConversion.wire(value), JsConversion.big(value));
        return this;
    }

    public boolean has(Object value) {
        return Boolean.TRUE.equals(apply("(function (s, v, vb) { return s.has(vb ? BigInt(v) : v); })",
                JsConversion.wire(value), JsConversion.big(value)));
    }

    public boolean delete(Object value) {
        return Boolean.TRUE.equals(apply("(function (s, v, vb) { return s.delete(vb ? BigInt(v) : v); })",
                JsConversion.wire(value), JsConversion.big(value)));
    }

    public long size() {
        Object value = await(op(JsObjects.OP_GET_PROPERTY, "size"));
        return value instanceof Number number ? number.longValue() : 0;
    }

    public void clear() {
        await(op(JsObjects.OP_CALL_METHOD, "clear"));
    }

    /**
     * Reads the entire {@code Set} into Java using the same conversion rules as {@link JsMap#toMap()},
     * without relying on a JSON snapshot. Returns an unmodifiable set.
     */
    public Set<Object> toSet() {
        requireOpen();
        @SuppressWarnings("unchecked")
        Set<Object> result = (Set<Object>) new JsConversion().set(this);
        requireOpen();
        return result;
    }

    /**
     * Same as {@link #toSet()}, requiring non-null elements to be convertible to {@code type},
     * or throwing {@link IllegalArgumentException}.
     */
    public <T> Set<T> toSet(Class<T> type) {
        Objects.requireNonNull(type, "type");
        Set<T> out = new LinkedHashSet<>();
        for (Object item : toSet()) {
            out.add(JsConversion.typed(item, type));
        }
        return Collections.unmodifiableSet(out);
    }

    private void requireOpen() {
        if (isClosed()) throw new ObjectClosedException("This JavaScript Set is already closed or invalidated");
    }
}
