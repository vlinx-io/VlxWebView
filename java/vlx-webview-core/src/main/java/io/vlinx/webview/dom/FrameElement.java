package io.vlinx.webview.dom;

import java.util.Optional;

/** An HTML {@code <iframe>} or {@code <frame>} element. */
public class FrameElement extends Element {

    FrameElement(Dom dom, DomContext context, long handle, NodeType type, String nodeName) {
        super(dom, context, handle, type, nodeName);
    }

    /**
     * Returns the {@link Document} hosted inside this frame element.
     *
     * <p><b>Only available for same-origin frames.</b> Cross-origin frames run in an isolated
     * renderer context and enforce the browser's same-origin policy, returning empty here.
     */
    public Optional<Document> contentDocument() {
        Node node = dom.materialize(call(DomOps.FRAME_CONTENT_DOCUMENT).node);
        return node instanceof Document document ? Optional.of(document) : Optional.empty();
    }
}
