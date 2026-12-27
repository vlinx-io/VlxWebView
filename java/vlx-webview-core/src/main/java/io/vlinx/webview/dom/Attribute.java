package io.vlinx.webview.dom;

import java.util.Optional;

/**
 * A DOM attribute node. In the DOM tree, attributes are nodes whose value is exposed via {@link #nodeValue()}.
 */
public class Attribute extends Node {

    Attribute(Dom dom, DomContext context, long handle, NodeType type, String nodeName) {
        super(dom, context, handle, type, nodeName);
    }

    /** Returns the {@link Element} to which this attribute is attached, or empty if detached. */
    public Optional<Element> ownerElement() {
        Node node = dom.materialize(call(DomOps.OWNER_ELEMENT).node);
        return node instanceof Element element ? Optional.of(element) : Optional.empty();
    }
}
