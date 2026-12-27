package io.vlinx.webview;

/**
 * Thrown when attempting to use an object that has already been closed or invalidated.
 *
 * <p>DOM nodes are the most common source: invoking any method after {@code node.close()}, or accessing
 * a node obtained prior to a page navigation or reload, throws this exception.
 *
 * <p>Every navigation replaces the entire DOM tree, invalidating all previously acquired node references.
 * Re-query nodes from {@code frame.document()} after navigation completes.
 */
public class ObjectClosedException extends IllegalStateException {

    public ObjectClosedException(String message) {
        super(message);
    }
}
