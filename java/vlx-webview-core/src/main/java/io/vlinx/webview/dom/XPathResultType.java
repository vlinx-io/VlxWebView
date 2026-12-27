package io.vlinx.webview.dom;

/**
 * Desired result representation for XPath evaluation, aligned with W3C DOM {@code XPathResult}
 * numeric codes and JxBrowser constant names.
 *
 * <p>Commonly used options are {@link #ANY} (let the expression decide),
 * {@link #ORDERED_NODE_SNAPSHOT} (snapshot of matching nodes in document order), and
 * {@link #FIRST_ORDERED_NODE} (only the first matching node in document order).
 */
public enum XPathResultType {

    /** Determined automatically by the expression (e.g. number, string, boolean, or unordered node iterator). */
    ANY(0),
    NUMBER(1),
    STRING(2),
    BOOLEAN(3),
    /** Node-set iterator without guaranteed document order. */
    UNORDERED_NODE_ITERATOR(4),
    /** Node-set iterator in document order. */
    ORDERED_NODE_ITERATOR(5),
    /** Static node-set snapshot without guaranteed document order. */
    UNORDERED_NODE_SNAPSHOT(6),
    /** Static node-set snapshot in document order. */
    ORDERED_NODE_SNAPSHOT(7),
    /** Any single matching node from the result set. */
    ANY_UNORDERED_NODE(8),
    /** The first matching node in document order. */
    FIRST_ORDERED_NODE(9),
    /** Fallback for unrecognized future DOM XPath result type codes. */
    UNRECOGNIZED(-1);

    private final int code;

    XPathResultType(int code) {
        this.code = code;
    }

    public int code() {
        return code;
    }

    public static XPathResultType fromCode(int code) {
        for (XPathResultType type : values()) {
            if (type.code == code) {
                return type;
            }
        }
        return UNRECOGNIZED;
    }
}
