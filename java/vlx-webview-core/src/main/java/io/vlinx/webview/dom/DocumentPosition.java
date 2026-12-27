package io.vlinx.webview.dom;

import java.util.EnumSet;
import java.util.Set;

/**
 * Relative tree order and containment flags between two DOM nodes, corresponding to the bitmask
 * returned by DOM {@code Node.compareDocumentPosition}.
 *
 * <p>Results are returned as a {@link Set} because flags combine: when one node contains another,
 * it also precedes it in document order, so {@link #CONTAINS} and {@link #PRECEDING} appear together.
 */
public enum DocumentPosition {

    /** The two nodes do not belong to the same document tree. */
    DISCONNECTED(1),
    /** The other node precedes this node in document order. */
    PRECEDING(2),
    /** The other node follows this node in document order. */
    FOLLOWING(4),
    /** The other node is an ancestor of this node. */
    CONTAINS(8),
    /** The other node is a descendant of this node. */
    CONTAINED_BY(16),
    /** The relative order is implementation-specific and not guaranteed to be stable across calls. */
    IMPLEMENTATION_SPECIFIC(32);

    private final int mask;

    DocumentPosition(int mask) {
        this.mask = mask;
    }

    public int mask() {
        return mask;
    }

    /** Decodes a DOM {@code compareDocumentPosition} bitmask into a set of flags. */
    public static Set<DocumentPosition> fromMask(int bits) {
        EnumSet<DocumentPosition> result = EnumSet.noneOf(DocumentPosition.class);
        for (DocumentPosition position : values()) {
            if ((bits & position.mask) != 0) {
                result.add(position);
            }
        }
        return result;
    }
}
