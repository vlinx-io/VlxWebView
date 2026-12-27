package io.vlinx.webview.dom;

import io.vlinx.webview.dom.event.CustomEvent;
import io.vlinx.webview.dom.event.CustomEventParams;
import io.vlinx.webview.dom.event.Event;
import io.vlinx.webview.dom.event.EventParams;
import io.vlinx.webview.dom.event.EventType;
import io.vlinx.webview.dom.event.Events;
import io.vlinx.webview.dom.event.KeyEvent;
import io.vlinx.webview.dom.event.KeyEventParams;
import io.vlinx.webview.dom.event.MouseEvent;
import io.vlinx.webview.dom.event.MouseEventParams;
import io.vlinx.webview.dom.event.TouchEvent;
import io.vlinx.webview.dom.event.TouchEventParams;
import io.vlinx.webview.dom.event.WheelEvent;
import io.vlinx.webview.dom.event.WheelEventParams;
import io.vlinx.webview.frame.Frame;

import java.util.Optional;

/**
 * A DOM document, representing the root of the DOM tree, obtained via {@code frame.document()}.
 */
public class Document extends Node {

    Document(Dom dom, DomContext context, long handle, NodeType type, String nodeName) {
        super(dom, context, handle, type, nodeName);
    }

    /** Returns the {@link Frame} owning this document (for a same-origin child frame obtained via {@code contentDocument()}, returns that child frame). */
    public Frame frame() {
        checkAlive();
        Frame own = dom.frame();
        String id = call(DomOps.DOCUMENT_FRAME).asString();
        if ("-".equals(id)) return own;
        return own.frameOf(java.util.Map.of("id", id, "main", id.isEmpty() ? "1" : "0", "name", "", "url", ""));
    }

    /**
     * Creates a new element with the given tag name. <b>The newly created element is detached</b>
     * until inserted into the document via {@code appendChild} or {@code insertChild}.
     */
    public Element createElement(String tagName) {
        java.util.Objects.requireNonNull(tagName, "tagName");
        if (tagName.isBlank()) throw new IllegalArgumentException("Tag name must not be empty or blank");
        Node node = dom.materialize(call(DomOps.CREATE_ELEMENT, DomValue.of(tagName)).node);
        if (node instanceof Element element) {
            return element;
        }
        throw new DomException("Failed to create element: " + tagName);
    }

    /** Creates an empty detached text node. */
    public Node createTextNode() {
        return createTextNode("");
    }

    /** Creates a detached text node containing {@code text}. */
    public Node createTextNode(String text) {
        Node node = dom.materialize(call(DomOps.CREATE_TEXT_NODE, DomValue.of(text)).node);
        if (node == null) {
            throw new DomException("Failed to create text node");
        }
        return node;
    }

    /**
     * Creates a synthetic DOM event to be dispatched via {@link io.vlinx.webview.dom.event.EventTarget#dispatch}.
     *
     * <p>Before dispatch, the event exists only on the Java side with no target, phase {@code NONE},
     * and {@code isTrusted == false}. Once dispatched, both page listeners and Java listeners on the
     * target hierarchy receive it.
     */
    public Event createEvent(EventType type, EventParams params) {
        checkAlive();
        return Events.create(type, params);
    }

    /** Creates a synthetic {@link CustomEvent} whose JSON-serialized payload is exposed as {@code event.detail} in the page. */
    public CustomEvent createCustomEvent(EventType type, CustomEventParams params) {
        checkAlive();
        return (CustomEvent) Events.create(type, params);
    }

    public MouseEvent createMouseEvent(EventType type, MouseEventParams params) {
        checkAlive();
        return (MouseEvent) Events.create(type, params);
    }

    public WheelEvent createWheelEvent(EventType type, WheelEventParams params) {
        checkAlive();
        return (WheelEvent) Events.create(type, params);
    }

    public KeyEvent createKeyUpEvent(KeyEventParams params) {
        checkAlive();
        return (KeyEvent) Events.create(EventType.KEY_UP, params);
    }

    public KeyEvent createKeyDownEvent(KeyEventParams params) {
        checkAlive();
        return (KeyEvent) Events.create(EventType.KEY_DOWN, params);
    }

    public KeyEvent createKeyPressEvent(KeyEventParams params) {
        checkAlive();
        return (KeyEvent) Events.create(EventType.KEY_PRESS, params);
    }

    /** Creates a synthetic {@link TouchEvent} from {@link TouchEventParams}. */
    public TouchEvent createTouchEvent(EventType type, TouchEventParams params) {
        checkAlive();
        return (TouchEvent) Events.create(type, params);
    }

    /** Returns the root document element (e.g. {@code <html>} in an HTML document), or empty if the document has no root element. */
    public Optional<Element> documentElement() {
        Node node = dom.materialize(call(DomOps.DOCUMENT_ELEMENT).node);
        return node instanceof Element element ? Optional.of(element) : Optional.empty();
    }

    /**
     * Returns the base URI of the document used to resolve relative URLs.
     *
     * <p>Falls back to the document URL when no {@code <base>} element is present, or
     * {@code about:blank} before any document is loaded.
     */
    public String baseUri() {
        return call(DomOps.BASE_URI).asString();
    }

    /**
     * Returns the currently focused element within this document, or empty if no element holds focus.
     *
     * <p>Note that when no specific focusable element is active, DOM {@code activeElement} points
     * to {@code <body>}; that default state is not treated as a focused element and returns empty.
     */
    public Optional<Element> focusedElement() {
        Node node = dom.materialize(call(DomOps.FOCUSED_ELEMENT).node);
        return node instanceof Element element ? Optional.of(element) : Optional.empty();
    }
}
