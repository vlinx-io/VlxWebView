package io.vlinx.webview.js;

import io.vlinx.webview.ObjectClosedException;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** Handle to a live JavaScript {@code Array} inside a page. */
public class JsArray extends JsObject {

    JsArray(JsTransport transport, long id, String typeName, String json) {
        super(transport, id, typeName, json);
    }

    public boolean set(long index, Object value) {
        // Maximum valid JS array index is 2^32 - 2 (max array length 2^32 - 1); larger indices become ordinary properties.
        if (index < 0 || index >= 0xffff_ffffL) {
            throw new IllegalArgumentException("Array index out of JavaScript range: " + index);
        }
        if (JsConversion.big(value)) {
            return Boolean.TRUE.equals(apply("(function (a, i, s) { a[i] = BigInt(s); return true; })",
                    index, JsConversion.wire(value)));
        }
        return Boolean.TRUE.equals(await(op(JsObjects.OP_SET_PROPERTY, String.valueOf(index), value)));
    }

    @SuppressWarnings("unchecked")
    public <T> T get(long index) {
        if (index < 0 || index >= length()) {
            throw new IllegalArgumentException("Array index out of bounds: " + index);
        }
        return (T) JsConversion.single(apply("(function (a, i) { var v = a[i]; return " + JsConversion.BOX + "; })", index));
    }

    public long length() {
        Object value = await(op(JsObjects.OP_GET_PROPERTY, "length"));
        return value instanceof Number number ? number.longValue() : 0;
    }

    /** Reads and converts all array elements into an unmodifiable {@link List} (preserving {@code null} elements). Nested collections are converted recursively. */
    public List<Object> toList() {
        requireAlive();
        List<Object> result = new JsConversion().array(this);
        requireAlive();
        return result;
    }

    public <T> List<T> toList(Class<T> type) {
        requireAlive();
        Objects.requireNonNull(type, "type");
        List<T> out = new ArrayList<>();
        for (Object item : toList()) {
            out.add(JsConversion.typed(item, type));
        }
        requireAlive();
        return Collections.unmodifiableList(out);
    }

    void requireAlive() {
        if (isClosed()) {
            throw new ObjectClosedException("JavaScript array is already closed or invalid");
        }
    }
}
