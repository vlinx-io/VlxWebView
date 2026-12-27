package io.vlinx.webview.dom;

/**
 * An HTML {@code <textarea>} multi-line text input element.
 *
 * <p>Inherits {@link FormControlElement#value()} and {@link FormControlElement#value(String)} for
 * reading and updating its text content, matching JxBrowser's {@code TextAreaElement}.
 */
public class TextAreaElement extends FormControlElement {

    TextAreaElement(Dom dom, DomContext context, long handle, NodeType type, String nodeName) {
        super(dom, context, handle, type, nodeName);
    }
}
