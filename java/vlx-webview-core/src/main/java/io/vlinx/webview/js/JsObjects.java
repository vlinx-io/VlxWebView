package io.vlinx.webview.js;

import io.vlinx.webview.Json;

import java.util.ArrayList;
import java.util.List;

/** Factory and opcode definitions for {@link JsObject} instances. <b>Internal use only</b>; used by the codec layer to instantiate subclasses by JS type name. */
public final class JsObjects {

    /** Operation codes corresponding 1-to-1 with {@code RunObjectOp} in the renderer process. */
    public static final int OP_PROPERTY_NAMES = 0;
    public static final int OP_OWN_PROPERTY_NAMES = 1;
    public static final int OP_HAS_PROPERTY = 2;
    public static final int OP_GET_PROPERTY = 3;
    public static final int OP_SET_PROPERTY = 4;
    public static final int OP_DELETE_PROPERTY = 5;
    public static final int OP_CALL_METHOD = 6;
    public static final int OP_INVOKE = 7;
    public static final int OP_APPLY = 8;
    public static final int OP_PROMISE_THEN = 9;
    public static final int OP_ARRAY_BUFFER_BYTES = 10;
    public static final int OP_PROMISE_CHAIN = 11;

    /** Selects and instantiates the appropriate {@link JsObject} subclass for the in-page type name. */
    public static JsObject wrap(JsTransport transport, long id, String typeName, String json) {
        return switch (typeName) {
            case "Array" -> new JsArray(transport, id, typeName, json);
            case "Function" -> new JsFunction(transport, id, typeName, json);
            case "Promise" -> new JsPromise(transport, id, typeName, json);
            case "Map" -> new JsMap(transport, id, typeName, json);
            case "Set" -> new JsSet(transport, id, typeName, json);
            case "ArrayBuffer" -> new JsArrayBuffer(transport, id, typeName, json);
            case "Symbol" -> new JsSymbol(transport, id, typeName, json);
            default -> new JsObject(transport, id, typeName, json);
        };
    }

    /** Records the owning frame (host frame identifier; empty string denotes the main frame). <b>Internal use only</b>. */
    public static void bindFrame(JsObject object, String frameId) {
        object.frameId = frameId == null ? "" : frameId;
    }

    /** Parses a JSON array of property names returned by the renderer into an immutable list. */
    static List<String> names(Object value) {
        List<String> out = new ArrayList<>();
        if (value instanceof String json && Json.parse(json) instanceof List<?> items) {
            for (Object item : items) {
                out.add(String.valueOf(item));
            }
        }
        return List.copyOf(out);
    }

    /** Coerces an already-decoded value to the requested target type (converting between numeric types and casting otherwise). */
    @SuppressWarnings("unchecked")
    static <T> T convert(Object value, Class<T> type) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            if (type == Integer.class || type == int.class) {
                return (T) Integer.valueOf(number.intValue());
            }
            if (type == Long.class || type == long.class) {
                return (T) Long.valueOf(number.longValue());
            }
            if (type == Double.class || type == double.class) {
                return (T) Double.valueOf(number.doubleValue());
            }
            if (type == Float.class || type == float.class) {
                return (T) Float.valueOf(number.floatValue());
            }
        }
        if (type == String.class && !(value instanceof String)) {
            return (T) String.valueOf(value);
        }
        return type.cast(value);
    }

    private JsObjects() {
    }
}
