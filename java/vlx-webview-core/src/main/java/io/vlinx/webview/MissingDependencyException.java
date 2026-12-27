package io.vlinx.webview;

/**
 * Thrown when the native host process cannot be started because the executable does not exist,
 * lacks execute permissions, or is missing adjacent browser engine files.
 * The exception message identifies the path and missing dependency.
 */
public class MissingDependencyException extends RuntimeException {

    public MissingDependencyException(String message) {
        super(message);
    }

    public MissingDependencyException(String message, Throwable cause) {
        super(message, cause);
    }
}
