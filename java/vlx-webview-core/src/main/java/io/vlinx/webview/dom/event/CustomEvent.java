package io.vlinx.webview.dom.event;

import io.vlinx.webview.dom.Node;

/**
 * A DOM {@code CustomEvent} carrying an arbitrary payload accessible via {@link #detail()}.
 *
 * <p>The detail payload is serialized across processes as JSON, so on the Java side it arrives as
 * a {@code Map}, {@code List}, {@code String}, {@code Long}, {@code Double}, {@code Boolean}, or
 * {@code null}. Non-JSON-serializable values in the page (such as functions, DOM nodes, or
 * circular structures) deserialize as {@code null}.
 */
public class CustomEvent extends Event {

    private final Object detail;

    CustomEvent(EventType type, Node target, Node currentTarget, EventPhase phase,
                boolean bubbles, boolean cancelable, boolean trusted, Object detail) {
        super(type, target, currentTarget, phase, bubbles, cancelable, trusted);
        this.detail = detail;
    }

    @SuppressWarnings("unchecked")
    public <T> T detail() {
        return (T) detail;
    }
}
