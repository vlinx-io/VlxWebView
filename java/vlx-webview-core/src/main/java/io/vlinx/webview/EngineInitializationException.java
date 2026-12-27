package io.vlinx.webview;

/**
 * Thrown when an {@link Engine} fails to initialize. Corresponds to
 * {@code com.teamdev.jxbrowser.engine.EngineInitializationException}, with package-private constructors.
 */
public class EngineInitializationException extends RuntimeException {

    EngineInitializationException() {
        super();
    }

    EngineInitializationException(String message) {
        super(message);
    }

    EngineInitializationException(Throwable cause) {
        super(cause);
    }

    EngineInitializationException(String message, Throwable cause) {
        super(message, cause);
    }
}
