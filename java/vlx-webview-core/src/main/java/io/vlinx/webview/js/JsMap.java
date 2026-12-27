package io.vlinx.webview.js;

import io.vlinx.webview.ObjectClosedException;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Represents a JavaScript {@code Map} in a page. */
public class JsMap extends JsObject {

    JsMap(JsTransport transport, long id, String typeName, String json) {
        super(transport, id, typeName, json);
    }

    public JsMap set(Object key, Object value) {
        apply("(function (m, k, kb, v, vb) { m.set(kb ? BigInt(k) : k, vb ? BigInt(v) : v); return true; })",
                JsConversion.wire(key), JsConversion.big(key), JsConversion.wire(value), JsConversion.big(value));
        return this;
    }

    /**
     * Returns the value associated with {@code key}, or {@code null} if the key is absent.
     * {@code Number} values map to {@link Double}, {@code BigInt} to {@link java.math.BigInteger},
     * and other objects remain live {@link JsObject} handles.
     */
    @SuppressWarnings("unchecked")
    public <T> T get(Object key) {
        return (T) JsConversion.single(apply("(function (m, k, kb) { var v = m.get(kb ? BigInt(k) : k); return "
                + JsConversion.BOX + "; })", JsConversion.wire(key), JsConversion.big(key)));
    }

    public boolean has(Object key) {
        return Boolean.TRUE.equals(apply("(function (m, k, kb) { return m.has(kb ? BigInt(k) : k); })",
                JsConversion.wire(key), JsConversion.big(key)));
    }

    public boolean delete(Object key) {
        return Boolean.TRUE.equals(apply("(function (m, k, kb) { return m.delete(kb ? BigInt(k) : k); })",
                JsConversion.wire(key), JsConversion.big(key)));
    }

    public long size() {
        Object value = await(op(JsObjects.OP_GET_PROPERTY, "size"));
        return value instanceof Number number ? number.longValue() : 0;
    }

    public void clear() {
        await(op(JsObjects.OP_CALL_METHOD, "clear"));
    }

    /**
     * Reads the entire {@code Map} into Java, converting entries individually according to the
     * standard value mapping rules ({@code Number} maps to {@link Double}, nested {@code Map}/{@code Set}/arrays
     * are converted recursively, plain objects remain live {@link JsObject} instances, and each JS object
     * is converted only once) without relying on a JSON snapshot. Returns an unmodifiable map.
     */
    public Map<Object, Object> toMap() {
        requireOpen();
        @SuppressWarnings("unchecked")
        Map<Object, Object> result = (Map<Object, Object>) new JsConversion().map(this);
        requireOpen();
        return result;
    }

    /**
     * Same as {@link #toMap()}, requiring non-null keys and values to be convertible to
     * {@code keyType} and {@code valueType} respectively, or throwing {@link IllegalArgumentException}.
     */
    public <K, V> Map<K, V> toMap(Class<K> keyType, Class<V> valueType) {
        Objects.requireNonNull(keyType, "keyType");
        Objects.requireNonNull(valueType, "valueType");
        Map<K, V> out = new LinkedHashMap<>();
        for (Map.Entry<Object, Object> entry : toMap().entrySet()) {
            out.put(JsConversion.typed(entry.getKey(), keyType), JsConversion.typed(entry.getValue(), valueType));
        }
        return Collections.unmodifiableMap(out);
    }

    private void requireOpen() {
        if (isClosed()) throw new ObjectClosedException("This JavaScript Map is already closed or invalidated");
    }
}
