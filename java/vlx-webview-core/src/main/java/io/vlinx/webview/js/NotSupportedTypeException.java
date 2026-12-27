package io.vlinx.webview.js;

/** Thrown when runtime JavaScript access registration does not support the given type (e.g., enums or annotations). */
public final class NotSupportedTypeException extends RuntimeException {
    NotSupportedTypeException(String typeName) {
        super("Type is not supported for JavaScript registration: " + typeName);
    }
}
