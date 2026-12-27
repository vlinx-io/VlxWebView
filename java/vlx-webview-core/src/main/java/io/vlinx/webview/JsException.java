package io.vlinx.webview;

/**
 * Thrown when JavaScript execution in the page raises an exception.
 *
 * <p>The future returned by {@link Browser#executeJavaScript} completes exceptionally with this type,
 * carrying the V8 error message followed by the source line number. Syntax errors that prevent a script
 * from running are reported through this exception as well.
 */
public class JsException extends RuntimeException {

    public JsException(String message) {
        super(message);
    }
}
