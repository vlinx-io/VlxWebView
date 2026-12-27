package io.vlinx.webview.dom;

import java.util.List;
import java.util.Optional;

/**
 * Result of evaluating an XPath expression.
 *
 * <p>Check the result kind before reading its value (for example, check {@link #isNumber()} before
 * calling {@link #asNumber()}); reading an incompatible representation throws
 * {@link XPathException}. Use {@link #type()} to inspect the effective result type; when evaluated
 * with {@link XPathResultType#ANY}, the actual type is determined by the expression itself.
 *
 * <p>Value accessors verify that the owning document is still alive, whereas type predicates read
 * the resolved type locally. Iterator results are fetched eagerly from the renderer in a single
 * batch and do not perform live DOM mutation invalidation checks during iteration.
 */
public final class XPathResult {

    private final Document document;
    private final XPathResultType type;
    private final double number;
    private final String text;
    private final boolean flag;
    private final List<Node> nodes;
    private int cursor;

    XPathResult(Document document, XPathResultType type, double number, String text,
                boolean flag, List<Node> nodes) {
        this.document = document;
        this.type = type;
        this.number = number;
        this.text = text;
        this.flag = flag;
        this.nodes = nodes;
    }

    /** Returns the effective result type (the concrete resolved type when evaluated with {@code ANY}). */
    public XPathResultType type() {
        return type;
    }

    public boolean isNumber() {
        return type == XPathResultType.NUMBER;
    }

    public double asNumber() {
        require(isNumber(), "a number");
        return number;
    }

    public boolean isString() {
        return type == XPathResultType.STRING;
    }

    public String asString() {
        require(isString(), "a string");
        return text;
    }

    public boolean isBoolean() {
        return type == XPathResultType.BOOLEAN;
    }

    public boolean asBoolean() {
        require(isBoolean(), "a boolean");
        return flag;
    }

    /** Returns {@code true} if evaluated as {@code ANY_UNORDERED_NODE} or {@code FIRST_ORDERED_NODE}. */
    public boolean isSingleNode() {
        return type == XPathResultType.ANY_UNORDERED_NODE
                || type == XPathResultType.FIRST_ORDERED_NODE;
    }

    public Optional<Node> asSingleNode() {
        require(isSingleNode(), "a single node");
        return nodes.isEmpty() ? Optional.empty() : Optional.of(nodes.get(0));
    }

    public boolean isIterator() {
        return type == XPathResultType.UNORDERED_NODE_ITERATOR
                || type == XPathResultType.ORDERED_NODE_ITERATOR;
    }

    /** Advances and returns the next node in the iterator result, or empty when exhausted. */
    public Optional<Node> iterateNext() {
        require(isIterator(), "a node iterator");
        return cursor < nodes.size() ? Optional.of(nodes.get(cursor++)) : Optional.empty();
    }

    public boolean isSnapshotNodes() {
        return type == XPathResultType.UNORDERED_NODE_SNAPSHOT
                || type == XPathResultType.ORDERED_NODE_SNAPSHOT;
    }

    public List<Node> asSnapshotNodes() {
        require(isSnapshotNodes(), "a node snapshot");
        return List.copyOf(nodes);
    }

    private void require(boolean matched, String wanted) {
        document.checkAlive();
        if (!matched) {
            throw new XPathException("XPath result is " + type + ", not " + wanted
                    + ". Check the corresponding isXxx() method before accessing the value.");
        }
    }

    @Override
    public String toString() {
        return switch (type) {
            case NUMBER -> "XPath number result: " + number;
            case STRING -> "XPath string result: " + text;
            case BOOLEAN -> "XPath boolean result: " + flag;
            default -> "XPath " + type + " result, " + nodes.size() + " nodes";
        };
    }
}
