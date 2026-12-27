package io.vlinx.webview.os;

/**
 * Thrown when the runtime environment does not meet requirements (unsupported platform or architecture,
 * or missing runtime dependencies). The message details which requirement failed.
 */
public class EnvironmentException extends RuntimeException {

    public EnvironmentException(String message) {
        super(message);
    }

    public EnvironmentException(String message, Throwable cause) {
        super(message, cause);
    }
}
