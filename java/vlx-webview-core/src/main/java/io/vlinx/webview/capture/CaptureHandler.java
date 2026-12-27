package io.vlinx.webview.capture;

/**
 * Callback invoked when a web page initiates screen capture to select which source to capture.
 * Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.browser.callback.StartCaptureSessionCallback}.
 *
 * <p>Install via {@code browser.screenCapture().setHandler(...)}. When no handler is installed,
 * capture proceeds using the engine default (the entire primary screen).
 */
@FunctionalInterface
public interface CaptureHandler {

    /**
     * Selects the capture decision for the incoming request.
     *
     * <p>Invoked on the browser instance's event thread. Avoid blocking for extended periods because
     * the page's {@code getDisplayMedia} Promise remains pending until this method returns. Because
     * this callback is synchronous, any interactive source selection UI must wait for user input
     * before returning while ensuring the event thread does not stall indefinitely.
     *
     * <p>Throwing an exception is treated as {@link CaptureDecision#cancel()}.
     */
    CaptureDecision onStart(CaptureRequest request);
}
