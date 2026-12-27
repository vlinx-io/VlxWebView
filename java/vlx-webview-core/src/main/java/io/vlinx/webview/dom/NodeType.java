package io.vlinx.webview.dom;

/**
 * DOM node types, aligned in constant names and numeric codes with JxBrowser's {@code NodeType}.
 *
 * <p>Two constant spellings intentionally match JxBrowser rather than the W3C DOM IDL names for
 * drop-in compatibility: {@link #C_DATA_SECTION_NODE} and
 * {@link #PROCESSING_INSTRUCTIONS_NODE}.
 *
 * <p>Legacy W3C node types deprecated in modern DOM specifications (such as {@code ENTITY} and
 * {@code NOTATION}) are omitted.
 */
public enum NodeType {

    ELEMENT_NODE(1),
    ATTRIBUTE_NODE(2),
    TEXT_NODE(3),
    C_DATA_SECTION_NODE(4),
    PROCESSING_INSTRUCTIONS_NODE(7),
    COMMENT_NODE(8),
    DOCUMENT_NODE(9),
    DOCUMENT_TYPE_NODE(10),
    DOCUMENT_FRAGMENT_NODE(11),
    /** Fallback for any DOM node type code not listed above. */
    UNRECOGNIZED(-1);

    private final int code;

    NodeType(int code) {
        this.code = code;
    }

    /** Returns the numeric W3C DOM {@code nodeType} code. */
    public int code() {
        return code;
    }

    public static NodeType fromCode(int code) {
        for (NodeType type : values()) {
            if (type.code == code) {
                return type;
            }
        }
        return UNRECOGNIZED;
    }
}
