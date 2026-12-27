package io.vlinx.webview.dom;

/**
 * Thrown when a DOM operation fails.
 *
 * <p>The exception message carries the error details reported by the host, typically caused by one
 * of three conditions: an exception thrown by a DOM API in the page (for example, an invalid
 * attribute name passed to {@code setAttribute}), a disconnected control channel, or a request
 * timeout.
 *
 * <p>Operations on an already closed or invalidated node throw
 * {@link io.vlinx.webview.ObjectClosedException} instead.
 */
public class DomException extends RuntimeException {

    public DomException(String message) {
        super(message);
    }

    public DomException(String message, Throwable cause) {
        super(message, cause);
    }
}
