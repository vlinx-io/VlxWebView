package io.vlinx.webview.dom;

import java.util.ArrayList;
import java.util.List;

/** An HTML {@code <form>} element. */
public class FormElement extends Element {

    FormElement(Dom dom, DomContext context, long handle, NodeType type, String nodeName) {
        super(dom, context, handle, type, nodeName);
    }

    /** Returns the raw {@code action} attribute value, or an empty string if absent. */
    public String action() {
        return attributeValue("action");
    }

    public String name() {
        return call(DomOps.FORM_NAME).asString();
    }

    /** Returns the raw {@code method} attribute value, or an empty string if absent. */
    public String method() {
        return attributeValue("method");
    }

    /**
     * Submits the form programmatically.
     *
     * <p><b>Note:</b> Like {@code HTMLFormElement.submit()}, this does not fire the {@code submit}
     * event or run constraint validation. Call {@code click()} on a submit button to trigger
     * validation and {@code submit} event handlers.
     */
    public void submit() {
        call(DomOps.FORM_SUBMIT);
    }

    /** Resets all controls in this form to their initial values. */
    public void reset() {
        call(DomOps.FORM_RESET);
    }

    /** Returns the form controls belonging to this form in document order. */
    public List<FormControlElement> controls() {
        List<Node> nodes = dom.materializeAll(call(DomOps.FORM_CONTROLS));
        List<FormControlElement> result = new ArrayList<>(nodes.size());
        for (Node node : nodes) {
            if (node instanceof FormControlElement control) {
                result.add(control);
            }
        }
        return List.copyOf(result);
    }
}
