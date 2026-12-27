package io.vlinx.webview.dom;

import java.util.ArrayList;
import java.util.List;

/** An HTML {@code <select>} drop-down or list box element. */
public class SelectElement extends FormControlElement {

    SelectElement(Dom dom, DomContext context, long handle, NodeType type, String nodeName) {
        super(dom, context, handle, type, nodeName);
    }

    /** Returns all {@link OptionElement} entries in document order. */
    public List<OptionElement> options() {
        List<Node> nodes = dom.materializeAll(call(DomOps.SELECT_OPTIONS));
        List<OptionElement> result = new ArrayList<>(nodes.size());
        for (Node node : nodes) {
            if (node instanceof OptionElement option) {
                result.add(option);
            }
        }
        return List.copyOf(result);
    }

    /** Returns {@code true} if multiple options can be selected simultaneously. */
    public boolean isMultiple() {
        return call(DomOps.SELECT_MULTIPLE).asBoolean();
    }

    public void multiple(boolean multiple) {
        call(DomOps.SET_SELECT_MULTIPLE, DomValue.of(multiple));
    }
}
