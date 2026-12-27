package io.vlinx.webview;

import io.vlinx.webview.protocol.BodyReader;
import io.vlinx.webview.protocol.BodyWriter;

/**
 * Wire encoding of JavaScript values on the control-plane protocol. The matching host implementation
 * lives in {@code native/host/src/js_value.cc}; tag numbers and field order must stay in sync.
 *
 * <p>Primitive values are serialized directly, while objects and arrays are represented by handle IDs
 * (with optional JSON snapshots when materialized as {@link JsHandle}).
 */
final class JsValues {

    static final int UNDEFINED = 0;
    static final int NULL = 1;
    static final int BOOL = 2;
    static final int INT = 3;
    static final int DOUBLE = 4;
    static final int STRING = 5;
    static final int OBJECT = 6;
    static final int EXCEPTION = 7;
    /** Raw byte sequence backing an ArrayBuffer. */
    static final int BYTES = 8;
    /** A Java reference registered by this Browser, also returned by its page proxy. */
    static final int JAVA_OBJECT = 9;
    static final int DOM_NODE = 10;
    /** A JsFunctionCallback registered by this Browser; a callable function in the page. */
    static final int JAVA_FUNCTION = 11;

    /** Factory converting object handles into Java wrappers (Browser supplies {@code JsObjects.wrap}). */
    interface ObjectFactory {
        Object create(long handle, String typeName, String json);
    }

    interface NodeFactory {
        Object create(long handle, int nodeType, String nodeName, long contextId);
    }

    interface NodeWriter {
        void write(BodyWriter writer, io.vlinx.webview.dom.Node node);
    }

    /** Registers a Java object sent to the page and returns its ID, or throws IllegalArgumentException if not accessible. */
    interface ObjectRegistrar {
        long register(Object object);
    }

    interface ObjectResolver {
        Object resolve(long id);
    }

    /**
     * Reads a serialized JavaScript value. Both {@code undefined} and {@code null} map to Java {@code null}
     * so callers do not have to check for a synthetic Undefined singleton alongside {@code null}.
     *
     * @throws JsException if the decoded payload represents a thrown JavaScript exception
     */
    static Object read(BodyReader reader) {
        return read(reader, JsHandle::new);
    }

    /** Same as {@link #read(BodyReader)}, materializing object handles via {@code factory} (such as {@code JsObject}). */
    static Object read(BodyReader reader, ObjectFactory factory) {
        return read(reader, factory, (handle, type, name, context) -> {
            throw new IllegalStateException("DOM node requires its owning Browser context registry");
        });
    }

    static Object read(BodyReader reader, ObjectFactory factory, NodeFactory nodes) {
        return read(reader, factory, nodes, id -> {
            throw new IllegalStateException("A Java reference requires its owning Browser registry");
        });
    }

    static Object read(BodyReader reader, ObjectFactory factory, NodeFactory nodes,
                       ObjectResolver objects) {
        int kind = reader.u8();
        return switch (kind) {
            case UNDEFINED, NULL -> null;
            case BOOL -> reader.u8() != 0;
            // Matches JxBrowser: every JavaScript Number maps to Double in Java, including integers.
            case INT -> (double) reader.i32();
            case DOUBLE -> reader.f64();
            case STRING -> reader.string();
            case OBJECT -> {
                long handle = reader.i64();
                String typeName = reader.string();
                String json = reader.string();
                yield factory.create(handle, typeName, json);
            }
            case EXCEPTION -> throw new JsException(reader.string());
            case BYTES -> reader.bytes();
            case JAVA_OBJECT, JAVA_FUNCTION -> {
                long id = reader.i64();
                Object original = objects.resolve(id);
                if (original == null) throw new JsException("Java reference is no longer registered: " + id);
                yield original;
            }
            case DOM_NODE -> nodes.create(reader.i64(), reader.i32(), reader.string(), reader.i64());
            default -> throw new IllegalStateException("Unrecognized JavaScript value kind: " + kind);
        };
    }

    /**
     * Writes a Java value without an object registrar (for basic Promise resolution).
     *
     * @throws IllegalArgumentException if the value type is not supported
     */
    static void write(BodyWriter writer, Object value) {
        write(writer, value, object -> {
            throw new IllegalArgumentException("No registry available for Java objects");
        });
    }

    /**
     * Writes a Java value: primitives are encoded directly, {@code byte[]} becomes an {@code ArrayBuffer},
     * {@code JsObject} is passed by handle, and {@code @JsAccessible} (or {@code JsAccessibleTypes}-approved)
     * objects are registered by ID and exposed as proxies in the page.
     *
     * @throws IllegalArgumentException if the value type is not supported
     */
    static void write(BodyWriter writer, Object value, ObjectRegistrar registrar) {
        write(writer, value, registrar, (body, node) -> {
            throw new IllegalArgumentException("DOM node requires its owning Browser context registry");
        });
    }

    static void write(BodyWriter writer, Object value, ObjectRegistrar registrar, NodeWriter nodes) {
        if (value instanceof io.vlinx.webview.dom.Node node) {
            writer.u8(DOM_NODE);
            nodes.write(writer, node);
            return;
        }
        if (value instanceof io.vlinx.webview.js.JsObject object) {
            writer.u8(OBJECT).i64(object.id()).string(object.typeName()).string("");
            return;
        }
        if (value instanceof JsHandle handle) {
            writer.u8(OBJECT).i64(handle.id()).string(handle.typeName()).string("");
            return;
        }
        if (value instanceof byte[] bytes) {
            writer.u8(BYTES).bytes(bytes);
            return;
        }
        if (value instanceof io.vlinx.webview.js.JsFunctionCallback) {
            writer.u8(JAVA_FUNCTION).i64(registrar.register(value));
            return;
        }
        if (value != null && !(value instanceof Boolean) && !(value instanceof Number)
                && !(value instanceof String) && !(value instanceof Character)) {
            if (!JavaMembers.canInject(value.getClass())) {
                throw new IllegalArgumentException("Cannot pass " + value.getClass().getName()
                        + " to JavaScript: primitives, byte[], and JsObject are passed directly; other objects must be"
                        + " annotated with @JsAccessible or registered via JsAccessibleTypes.makeAccessible(Class)");
            }
            writer.u8(JAVA_OBJECT).i64(registrar.register(value));
            return;
        }
        if (value instanceof Character c) {
            writer.u8(STRING).string(String.valueOf(c));
            return;
        }
        if (value == null) {
            writer.u8(NULL);
        } else if (value instanceof Boolean) {
            writer.u8(BOOL).u8((Boolean) value ? 1 : 0);
        } else if (value instanceof Byte || value instanceof Short || value instanceof Integer) {
            writer.u8(INT).i32(((Number) value).intValue());
        } else if (value instanceof Long) {
            writeLong(writer, (Long) value);
        } else if (value instanceof Float || value instanceof Double) {
            writer.u8(DOUBLE).f64(((Number) value).doubleValue());
        } else if (value instanceof String) {
            writer.u8(STRING).string((String) value);
        } else {
            throw new IllegalArgumentException(
                    "Cannot pass " + value.getClass().getName() + " to JavaScript; "
                            + "only null, booleans, numbers, and strings are supported");
        }
    }

    /**
     * JavaScript Numbers are IEEE-754 double-precision floats and represent integers exactly up to 2^53.
     * Values outside {@code int} range up to 2^53 are sent as doubles; larger values are rejected rather than
     * silently losing precision.
     */
    private static void writeLong(BodyWriter writer, long value) {
        if (value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE) {
            writer.u8(INT).i32((int) value);
        } else if (value >= -(1L << 53) && value <= (1L << 53)) {
            writer.u8(DOUBLE).f64(value);
        } else {
            throw new IllegalArgumentException(
                    "Integer " + value + " exceeds JavaScript's exact integer range and would lose precision");
        }
    }

    private JsValues() {
    }
}
