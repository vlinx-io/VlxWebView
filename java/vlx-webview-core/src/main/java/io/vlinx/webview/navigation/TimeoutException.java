package io.vlinx.webview.navigation;

/** Thrown when a navigation does not complete within the specified timeout. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.navigation.TimeoutException}. */
public final class TimeoutException extends RuntimeException {

    public TimeoutException(String message) {
        super(message);
    }

    public TimeoutException(String message, Throwable cause) {
        super(message, cause);
    }
}
