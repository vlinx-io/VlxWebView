package io.vlinx.webview.dom;

import io.vlinx.webview.protocol.BodyReader;
import io.vlinx.webview.protocol.BodyWriter;

import java.util.ArrayList;
import java.util.List;

/**
 * Wire representation of DOM call arguments and return values over the control-plane protocol.
 * Must stay in sync with {@code native/host/src/dom_value.cc} in both type tags and field layout.
 *
 * <p>Unlike {@code JsValues} (which models generic JavaScript primitives and objects),
 * {@code DomValue} carries structured DOM-specific payloads such as node references, node lists,
 * bounding rectangles, attribute maps, and XPath evaluation results.
 */
final class DomValue {

    static final int NONE = 0;
    static final int BOOL = 1;
    static final int INT = 2;
    static final int DOUBLE = 3;
    static final int STRING = 4;
    static final int NODE = 5;
    static final int NODE_LIST = 6;
    static final int STRING_LIST = 7;
    static final int RECT = 8;
    static final int STRING_MAP = 9;
    static final int XPATH = 10;

    /**
     * Wire reference to a DOM node across process boundaries.
     *
     * @param handle    node handle ID ({@code 0} denotes a null node)
     * @param nodeType  DOM {@code nodeType} code; see {@link NodeType}
     * @param nodeName  DOM {@code nodeName}
     * @param contextId ID of the owning page context, used for bulk invalidation when a context disappears
     */
    record NodeRef(long handle, int nodeType, String nodeName, long contextId) {
    }

    final int kind;
    final boolean boolValue;
    final int intValue;
    final double doubleValue;
    final String stringValue;
    final NodeRef node;
    final List<NodeRef> nodes;
    final List<String> strings;
    final double[] rect;

    private DomValue(int kind, boolean boolValue, int intValue, double doubleValue,
                     String stringValue, NodeRef node, List<NodeRef> nodes,
                     List<String> strings, double[] rect) {
        this.kind = kind;
        this.boolValue = boolValue;
        this.intValue = intValue;
        this.doubleValue = doubleValue;
        this.stringValue = stringValue;
        this.node = node;
        this.nodes = nodes;
        this.strings = strings;
        this.rect = rect;
    }

    static DomValue none() {
        return new DomValue(NONE, false, 0, 0, null, null, List.of(), List.of(), null);
    }

    static DomValue of(boolean value) {
        return new DomValue(BOOL, value, 0, 0, null, null, List.of(), List.of(), null);
    }

    static DomValue of(int value) {
        return new DomValue(INT, false, value, 0, null, null, List.of(), List.of(), null);
    }

    static DomValue of(double value) {
        return new DomValue(DOUBLE, false, 0, value, null, null, List.of(), List.of(), null);
    }

    static DomValue of(String value) {
        return new DomValue(STRING, false, 0, 0, value, null, List.of(), List.of(), null);
    }

    static DomValue of(NodeRef value) {
        return new DomValue(NODE, false, 0, 0, null, value, List.of(), List.of(), null);
    }

    boolean isNone() {
        return kind == NONE;
    }

    /** Returns the string value, or an empty string if absent. */
    String asString() {
        return kind == STRING ? stringValue : "";
    }

    boolean asBoolean() {
        return kind == BOOL && boolValue;
    }

    int asInt() {
        return switch (kind) {
            case INT -> intValue;
            case DOUBLE -> (int) doubleValue;
            default -> 0;
        };
    }

    double asDouble() {
        return switch (kind) {
            case DOUBLE -> doubleValue;
            case INT -> intValue;
            default -> 0;
        };
    }

    void write(BodyWriter writer) {
        writer.u8(kind);
        switch (kind) {
            case NONE -> {
            }
            case BOOL -> writer.u8(boolValue ? 1 : 0);
            case INT -> writer.i32(intValue);
            case DOUBLE -> writer.f64(doubleValue);
            case STRING -> writer.string(stringValue);
            case NODE -> writeNode(writer, node);
            default -> throw new IllegalStateException("Unexpected value kind in argument: " + kind);
        }
    }

    private static void writeNode(BodyWriter writer, NodeRef ref) {
        writer.i64(ref.handle()).i32(ref.nodeType()).string(ref.nodeName()).i64(ref.contextId());
    }

    private static NodeRef readNode(BodyReader reader) {
        return new NodeRef(reader.i64(), reader.i32(), reader.string(), reader.i64());
    }

    static DomValue read(BodyReader reader) {
        int kind = reader.u8();
        return switch (kind) {
            case NONE -> none();
            case BOOL -> of(reader.u8() != 0);
            case INT -> of(reader.i32());
            case DOUBLE -> of(reader.f64());
            case STRING -> of(reader.string());
            case NODE -> of(readNode(reader));
            case NODE_LIST -> {
                int count = reader.i32();
                List<NodeRef> items = new ArrayList<>(Math.max(0, count));
                for (int i = 0; i < count; i++) {
                    items.add(readNode(reader));
                }
                yield new DomValue(NODE_LIST, false, 0, 0, null, null, items, List.of(), null);
            }
            case STRING_LIST, STRING_MAP -> {
                int count = reader.i32();
                List<String> items = new ArrayList<>(Math.max(0, count));
                for (int i = 0; i < count; i++) {
                    items.add(reader.string());
                }
                yield new DomValue(kind, false, 0, 0, null, null, List.of(), items, null);
            }
            case RECT -> {
                double[] parts = {reader.f64(), reader.f64(), reader.f64(), reader.f64()};
                yield new DomValue(RECT, false, 0, 0, null, null, List.of(), List.of(), parts);
            }
            case XPATH -> {
                int type = reader.i32();
                double number = reader.f64();
                String text = reader.string();
                boolean flag = reader.u8() != 0;
                int count = reader.i32();
                List<NodeRef> items = new ArrayList<>(Math.max(0, count));
                for (int i = 0; i < count; i++) {
                    items.add(readNode(reader));
                }
                yield new DomValue(XPATH, flag, type, number, text, null, items, List.of(), null);
            }
            default -> throw new IllegalStateException("Unrecognized DOM value kind: " + kind);
        };
    }
}
