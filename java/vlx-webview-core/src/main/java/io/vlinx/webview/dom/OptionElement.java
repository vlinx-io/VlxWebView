package io.vlinx.webview.dom;

/**
 * An HTML {@code <option>} element inside a {@code <select>} list.
 *
 * <p>Note that {@code OptionElement} extends {@link Element} rather than {@link FormControlElement},
 * matching JxBrowser's type hierarchy. Read the displayed label via {@link #textContent()} and the
 * submitted option value via {@code attributeValue("value")}.
 */
public class OptionElement extends Element {

    OptionElement(Dom dom, DomContext context, long handle, NodeType type, String nodeName) {
        super(dom, context, handle, type, nodeName);
    }

    public boolean isSelected() {
        return call(DomOps.OPTION_SELECTED).asBoolean();
    }

    /**
     * Selects this option programmatically.
     *
     * <p>Like setting form control values directly, calling {@code select()} <b>does not fire a
     * {@code change} event</b> on the enclosing {@code <select>} element.
     */
    public void select() {
        call(DomOps.SET_OPTION_SELECTED, DomValue.of(true));
    }

    /**
     * Unselects this option. In a single-select {@code <select>} element, unselecting the active
     * option reverts selection to the first option per standard DOM behavior.
     */
    public void unselect() {
        call(DomOps.SET_OPTION_SELECTED, DomValue.of(false));
    }
}
