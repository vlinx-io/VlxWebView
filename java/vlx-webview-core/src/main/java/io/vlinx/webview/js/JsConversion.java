package io.vlinx.webview.js;

import io.vlinx.webview.JsException;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * Converts live JavaScript {@code Array}, {@code Map}, and {@code Set} objects into Java collections:
 * {@code Number} maps to {@link Double}, {@code BigInt} maps to {@link BigInteger}, {@code ArrayBuffer}
 * maps to {@code byte[]}, and nested collections are converted recursively while converting each
 * distinct JS object only once to preserve reference identity.
 */
final class JsConversion {
    /** Boxes bare JS {@code BigInt} and {@code Symbol} primitives that CEF V8 serialization cannot carry directly. */
    static final String BOX = "typeof v === 'bigint' || typeof v === 'symbol' ? Object(v) : v";

    /**
     * Converts a single element value according to single-read mapping rules: {@code Number} becomes
     * {@link Double}, {@code BigInt} becomes {@link BigInteger}, and objects (including collections) remain live handles.
     */
    static Object single(Object value) {
        if (value instanceof BigInteger) return value;
        if (value instanceof JsObject object && "BigInt".equals(object.typeName())) {
            try (object) {
                Object decimal = object.apply("(function (v) { return v.toString(); })");
                if (!(decimal instanceof String text)) {
                    throw new JsException("JavaScript BigInt did not return a decimal string");
                }
                return new BigInteger(text);
            }
        }
        if (value instanceof Number number) return number.doubleValue();
        return value;
    }

    /**
     * Serializes {@link BigInteger} across the wire as a decimal string to be reconstructed via
     * {@code BigInt(...)} in JavaScript. Pass {@code wire(x)} and {@code big(x)} as a pair and restore
     * with {@code if (xb) x = BigInt(x)}.
     */
    static Object wire(Object value) {
        return value instanceof java.math.BigInteger big ? big.toString() : value;
    }

    static boolean big(Object value) {
        return value instanceof java.math.BigInteger;
    }

    /** Enforces typed collection element conversion; non-null elements not assignable to {@code type} throw {@link IllegalArgumentException}. */
    static <T> T typed(Object item, Class<T> type) {
        if (item != null && !type.isInstance(item)) {
            throw new IllegalArgumentException("Element cannot be converted via JavaScript type mapping to "
                    + type.getName() + ": " + item.getClass().getName());
        }
        return item == null ? null : type.cast(item);
    }

    private final Map<Handle, Object> converted = new HashMap<>();
    private final List<Source> sources = new ArrayList<>();

    private record Source(JsObject object, Object result) { }

    private record Handle(JsTransport transport, long id) {
        Handle(JsObject object) { this(object.transport, object.id()); }
    }

    private Object previous(JsObject object) {
        Object result = converted.get(new Handle(object));
        if (result != null) return result;
        // Re-reading one V8 object may produce another handle. Compare the actual objects.
        for (Source source : sources) {
            if (source.object.transport == object.transport && !source.object.isClosed()
                    && Boolean.TRUE.equals(object.apply(
                    "(function (o, previous) { return o === previous; })", source.object))) {
                return source.result;
            }
        }
        return null;
    }

    private void remember(JsObject object, Object result) {
        converted.put(new Handle(object), result);
        sources.add(new Source(object, result));
    }

    List<Object> array(JsArray array) {
        array.requireAlive();
        @SuppressWarnings("unchecked")
        List<Object> previous = (List<Object>) previous(array);
        if (previous != null) return previous;
        long length = array.length();
        List<Object> out = new ArrayList<>((int) Math.min(length, 100_000));
        List<Object> result = Collections.unmodifiableList(out);
        remember(array, result);
        for (long i = 0; i < length; i++) {
            // CEF cannot carry a bare Symbol or BigInt. Box only those primitives
            // before crossing the existing object-operation transport.
            Object item = array.apply("(function (a, i) { var v = a[i]; "
                    + "return typeof v === 'bigint' || typeof v === 'symbol' ? Object(v) : v; })", i);
            out.add(value(item));
        }
        array.requireAlive();
        return result;
    }

    private Object value(Object value) {
        if (value instanceof BigInteger) return value;
        if (value instanceof JsObject object && "BigInt".equals(object.typeName())) {
            try (object) {
                Object decimal = object.apply("(function (v) { return v.toString(); })");
                if (!(decimal instanceof String text)) {
                    throw new JsException("JavaScript BigInt did not return a decimal string");
                }
                return new BigInteger(text);
            }
        }
        if (value instanceof Number number) return number.doubleValue();
        if (value instanceof JsArray array) return array(array);
        if (value instanceof JsArrayBuffer buffer) return buffer.bytes();
        if (value instanceof JsSet set) return set(set);
        if (value instanceof JsMap map) return map(map);
        return value;
    }

    Object set(JsSet set) {
        Object previous = previous(set);
        if (previous != null) return previous;
        var out = new LinkedHashSet<Object>();
        var result = Collections.unmodifiableSet(out);
        remember(set, result);
        Object values = set.apply("(function (s) { return Array.from(s.values()); })");
        if (!(values instanceof JsArray array)) {
            throw new JsException("Reading JavaScript Set elements did not return an array");
        }
        try (array) { out.addAll(array(array)); }
        return result;
    }

    Object map(JsMap map) {
        Object previous = previous(map);
        if (previous != null) return previous;
        var out = new LinkedHashMap<Object, Object>();
        var result = Collections.unmodifiableMap(out);
        remember(map, result);
        Object entries = map.apply("(function (m) { return Array.from(m.entries()); })");
        if (!(entries instanceof JsArray array)) {
            throw new JsException("Reading JavaScript Map entries did not return an array");
        }
        try (array) {
            for (Object entry : array(array)) {
                if (!(entry instanceof List<?> pair) || pair.size() != 2) {
                    throw new JsException("Invalid JavaScript Map entry shape");
                }
                out.put(pair.get(0), pair.get(1));
            }
        }
        return result;
    }
}
