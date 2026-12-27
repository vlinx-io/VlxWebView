package io.vlinx.webview.dom;

import io.vlinx.webview.ui.Rect;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A DOM element node representing an HTML or XML tag.
 *
 * <p>The tag name is returned by {@link #nodeName()}: uppercase in HTML documents (e.g.
 * {@code DIV}) and case-preserved in XML documents.
 */
public class Element extends Node {

    /** Vertical alignment mode for {@link Element#scrollIntoView(AlignTo)}. */
    public enum AlignTo {
        /** Aligns the top edge of the element with the top of the visible area. */
        TOP,
        /** Aligns the bottom edge of the element with the bottom of the visible area. */
        BOTTOM
    }

    Element(Dom dom, DomContext context, long handle, NodeType type, String nodeName) {
        super(dom, context, handle, type, nodeName);
    }

    /**
     * Moves keyboard focus to this element.
     *
     * <p><b>Has no effect unless the browser itself is focused</b>; call
     * {@code browser.setFocus(true)} first. In off-screen rendering there is no native OS window,
     * so browser focus state is controlled explicitly from Java.
     */
    public void focus() {
        call(DomOps.FOCUS);
    }

    /** Removes keyboard focus from this element. */
    public void blur() {
        call(DomOps.BLUR);
    }

    /** Scrolls the document so that this element becomes visible in the viewport. */
    public void scrollIntoView(AlignTo alignTo) {
        call(DomOps.SCROLL_INTO_VIEW, DomValue.of(alignTo == AlignTo.TOP));
    }

    /**
     * Returns the element's position and size relative to its owning document's <b>viewport</b>,
     * in logical pixels ({@code getBoundingClientRect()}).
     *
     * <p>Coordinates are relative to the top-left corner of the owning document's viewport and
     * change as the page scrolls. For elements inside child frames, coordinates are relative to
     * that child frame's viewport; use {@link #boundingClientRectInViewport()} for coordinates
     * relative to the top-level viewport. Elements hidden via {@code display:none} return an empty
     * zero-sized rectangle.
     *
     * <p>Floating-point values from the page are rounded to integers to match JxBrowser semantics.
     */
    public Rect boundingClientRect() {
        DomValue value = call(DomOps.BOUNDING_CLIENT_RECT);
        if (value.isNone() || value.rect == null) {
            return Rect.empty();
        }
        return Rect.of((int) Math.round(value.rect[0]), (int) Math.round(value.rect[1]),
                (int) Math.round(value.rect[2]), (int) Math.round(value.rect[3]));
    }

    /**
     * Returns the element's position and size relative to the <b>main frame viewport</b>. For
     * elements in the main frame this matches {@link #boundingClientRect()}; for elements inside
     * child frames it adds the accumulated offsets (including border and padding) of enclosing
     * iframe elements.
     *
     * <p><b>Note:</b> Only main frames and same-origin child frames are supported; throws
     * {@link IllegalStateException} if separated by a cross-origin frame boundary.
     */
    public Rect boundingClientRectInViewport() {
        Rect own = boundingClientRect();
        io.vlinx.webview.frame.Frame frame = document().frame();
        if (frame.isMain()) return own;
        String token = java.util.UUID.randomUUID().toString();
        putAttribute(RECT_MARKER, token);
        try {
            Object value = frame.executeJavaScript("(function(){var el=document.querySelector('[" + RECT_MARKER + "=\"" + token + "\"]');"
                    + "if(!el)return '';var r=el.getBoundingClientRect(),x=r.left,y=r.top,w=window;"
                    + "while(w!==w.top){var fe;try{fe=w.frameElement;}catch(e){fe=null;}if(!fe)return '';"
                    + "var fr=fe.getBoundingClientRect(),cs=w.parent.getComputedStyle(fe);"
                    + "x+=fr.left+fe.clientLeft+parseFloat(cs.paddingLeft);y+=fr.top+fe.clientTop+parseFloat(cs.paddingTop);w=w.parent;}"
                    + "return x+','+y+','+r.width+','+r.height;})()");
            String text = String.valueOf(value);
            if (text.isEmpty()) throw new IllegalStateException("the element is behind a cross-origin frame, which is not supported");
            String[] parts = text.split(",");
            return Rect.of((int) Math.round(Double.parseDouble(parts[0])), (int) Math.round(Double.parseDouble(parts[1])),
                    (int) Math.round(Double.parseDouble(parts[2])), (int) Math.round(Double.parseDouble(parts[3])));
        } finally {
            removeAttribute(RECT_MARKER);
        }
    }

    /** Temporary marker attribute used to locate this element inside a child frame. */
    private static final String RECT_MARKER = "data-vlx-rect-target";

    /**
     * Returns the value of an attribute. <b>Returns an empty string rather than {@code null} when
     * the attribute does not exist</b>, matching JxBrowser behavior. Use
     * {@link #hasAttribute(String)} to distinguish a missing attribute from an empty value.
     */
    public String attributeValue(String attrName) {
        return call(DomOps.ATTRIBUTE_VALUE, DomValue.of(attrName)).asString();
    }

    /** Sets or overwrites an attribute value on this element. */
    public void putAttribute(String attrName, String attrValue) {
        call(DomOps.PUT_ATTRIBUTE, DomValue.of(attrName), DomValue.of(attrValue));
    }

    /** Removes an attribute if present; does nothing if the attribute does not exist. */
    public void removeAttribute(String attrName) {
        call(DomOps.REMOVE_ATTRIBUTE, DomValue.of(attrName));
    }

    public boolean hasAttribute(String attrName) {
        return call(DomOps.HAS_ATTRIBUTE, DomValue.of(attrName)).asBoolean();
    }

    /**
     * Returns a live view of this element's attributes. Reads and writes act directly on the DOM;
     * use {@code attributes().asMap()} for an immutable snapshot.
     */
    public ElementAttributes attributes() {
        checkAlive();
        return new ElementAttributes(this);
    }

    /** Alternating list of attribute names and values used internally by {@link ElementAttributes}. */
    List<String> attributeNames() {
        return call(DomOps.ATTRIBUTES).strings;
    }

    /**
     * Returns the inner HTML markup of this element, excluding the element's own start/end tags.
     */
    public String innerHtml() {
        return call(DomOps.INNER_HTML).asString();
    }

    /**
     * Replaces the inner HTML of this element. <b>All existing child nodes are replaced</b>, so
     * previously obtained handles to old children now reference detached nodes.
     *
     * @return {@code true} if the inner HTML was updated successfully
     */
    public boolean innerHtml(String html) {
        return call(DomOps.SET_INNER_HTML, DomValue.of(html)).asBoolean();
    }

    /** Returns the outer HTML markup of this element, including its own start and end tags. */
    public String outerHtml() {
        return call(DomOps.OUTER_HTML).asString();
    }

    /**
     * Replaces this <b>entire element</b> (including itself) with the given HTML markup. After
     * replacement, this Java {@code Element} handle points to a detached node no longer in the
     * document tree.
     *
     * @return {@code true} if replaced; {@code false} if the element has no parent node
     */
    public boolean outerHtml(String html) {
        return call(DomOps.SET_OUTER_HTML, DomValue.of(html)).asBoolean();
    }

    /**
     * Returns the rendered text of this element.
     *
     * <p>Unlike {@link #textContent()}, {@code innerText} reflects layout-aware visible text
     * (excluding hidden elements and respecting rendered line breaks), whereas {@code textContent}
     * concatenates raw text nodes from source.
     */
    public String innerText() {
        return call(DomOps.INNER_TEXT).asString();
    }

    /**
     * Replaces the rendered text of this element. Line breaks are preserved as visible line breaks
     * and HTML markup is treated as literal text rather than parsed.
     *
     * @return {@code true} if updated successfully
     */
    public boolean innerText(String innerText) {
        return call(DomOps.SET_INNER_TEXT, DomValue.of(innerText)).asBoolean();
    }

    /**
     * Returns all attributes of this element as {@link Attribute} nodes.
     *
     * <p>Unlike {@code attributes().asMap()}, each returned {@link Attribute} is a full node handle
     * allowing owner inspection and value mutation, at the cost of allocating one handle per
     * attribute. Prefer {@code attributes().asMap()} when only reading attribute values.
     */
    public List<Attribute> attributeNodes() {
        List<Node> nodes = dom.materializeAll(call(DomOps.ATTRIBUTE_NODES));
        List<Attribute> result = new ArrayList<>(nodes.size());
        for (Node node : nodes) {
            if (node instanceof Attribute attribute) {
                result.add(attribute);
            }
        }
        return result;
    }
}
