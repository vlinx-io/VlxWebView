package io.vlinx.webview;

/**
 * Thrown when native Chromium host binaries could not be delivered to the target directory
 * (for example, missing platform binary JAR on the classpath, archive checksum mismatch,
 * disk write failure, or an error in a custom {@link BinariesDelivery}).
 * Corresponds to {@code com.teamdev.jxbrowser.engine.ChromiumBinariesDeliveryException}.
 */
public final class ChromiumBinariesDeliveryException extends EngineInitializationException {

    public ChromiumBinariesDeliveryException(String message) {
        super(message);
    }

    public ChromiumBinariesDeliveryException(Throwable cause) {
        super(cause);
    }

    public ChromiumBinariesDeliveryException(String message, Throwable cause) {
        super(message, cause);
    }
}
