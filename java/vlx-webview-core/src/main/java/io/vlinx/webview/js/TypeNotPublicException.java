package io.vlinx.webview.js;

/** Thrown when a type registered for runtime JavaScript access (or one of its enclosing types) is not {@code public}. */
public final class TypeNotPublicException extends RuntimeException {
    TypeNotPublicException(String typeName) {
        super("JavaScript access requires a public type: " + typeName);
    }
}
