package io.vlinx.webview.extensions;

/** Thrown when extension installation fails. The message contains the failure reason reported by the engine. */
public final class ExtensionInstallationException extends RuntimeException {

    public ExtensionInstallationException(String message) {
        super(message);
    }
}
