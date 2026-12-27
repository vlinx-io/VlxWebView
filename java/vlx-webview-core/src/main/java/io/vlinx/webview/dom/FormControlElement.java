package io.vlinx.webview.dom;

import java.util.Optional;

/**
 * A form control element: {@code <input>}, {@code <select>}, {@code <textarea>}, or {@code <button>}.
 */
public class FormControlElement extends Element {

    FormControlElement(Dom dom, DomContext context, long handle, NodeType type, String nodeName) {
        super(dom, context, handle, type, nodeName);
    }

    /** Returns {@code true} if this control is enabled (the inverse of the {@code disabled} attribute). */
    public boolean isEnabled() {
        return call(DomOps.CONTROL_ENABLED).asBoolean();
    }

    /**
     * Returns the current value of this control.
     *
     * <p>For text inputs and textareas this is their text content; for select elements this is the
     * {@code value} of the selected option.
     */
    public String value() {
        return call(DomOps.CONTROL_VALUE).asString();
    }

    /**
     * Sets the value of this control programmatically.
     *
     * <p><b>Setting the value directly does not fire {@code input} or {@code change} events</b>,
     * unlike interactive user typing. Pages relying on those events (such as live search inputs)
     * will not react; use {@code browser.sendKey*} methods to simulate real keyboard input.
     */
    public void value(String value) {
        call(DomOps.SET_CONTROL_VALUE, DomValue.of(value));
    }

    /** Returns the {@link FormElement} that owns this control, or empty if not associated with any form. */
    public Optional<FormElement> form() {
        Node node = dom.materialize(call(DomOps.CONTROL_FORM).node);
        return node instanceof FormElement form ? Optional.of(form) : Optional.empty();
    }
}
