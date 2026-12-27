package io.vlinx.webview.dom;

import java.util.HashMap;
import java.util.Map;

/**
 * Represents a page execution context and all DOM nodes belonging to it.
 *
 * <p>When a page navigates, reloads, or an iframe is destroyed, its entire DOM tree disappears.
 * The host pushes a notification and Java flips {@link #valid} to {@code false}, immediately
 * invalidating every {@link Node} in this context so subsequent operations throw
 * {@link io.vlinx.webview.ObjectClosedException} instead of failing with ambiguous errors.
 *
 * <p>Backed by a plain {@link HashMap}; callers synchronize externally on {@link Dom}'s lock.
 */
final class DomContext {

    final long id;
    private boolean valid = true;
    private final Map<Long, Node> nodes = new HashMap<>();

    DomContext(long id) {
        this.id = id;
    }

    boolean isValid() {
        return valid;
    }

    void invalidate() {
        valid = false;
        nodes.clear();
    }

    Node node(long handle) {
        return nodes.get(handle);
    }

    void put(long handle, Node node) {
        nodes.put(handle, node);
    }

    void remove(long handle) {
        nodes.remove(handle);
    }

    int liveNodeCount() {
        return nodes.size();
    }
}
