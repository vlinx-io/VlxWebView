package io.vlinx.webview.dom;

/**
 * Thrown when a synchronous DOM method is invoked on the control channel's reader thread, which
 * would otherwise deadlock.
 *
 * <p><b>Why only this thread is disallowed.</b> Synchronous DOM methods send a request and block
 * waiting for the response. The control channel's reader thread reads incoming messages from the
 * socket and wakes waiting callers. Any other thread can safely block waiting for that wakeup, but
 * if the reader thread itself blocks, nothing remains to read the response from the socket and the
 * call would hang forever.
 *
 * <p><b>When this happens.</b> Under default settings, user code never runs on the reader thread.
 * This exception is only encountered if {@code BrowserOptions.callbackExecutor} is configured with
 * an inline executor (such as {@code Runnable::run}), causing event callbacks to execute directly
 * on the reader thread and invoke synchronous DOM methods from there.
 *
 * <p><b>How to fix it.</b> Either use a dedicated executor for
 * {@code BrowserOptions.callbackExecutor} (the default behavior), or offload DOM work onto the DOM
 * worker thread via {@code frame.async(() -> ...)} or {@code node.async(() -> ...)}, inside which
 * synchronous DOM methods can be called normally.
 *
 * <p>Note: calling synchronous DOM methods on a UI thread (such as the Swing EDT) will not
 * deadlock, but may stall UI responsiveness because each call performs IPC across two process
 * boundaries; {@code async} is recommended on UI threads as well.
 */
public class DomThreadException extends DomException {

    public DomThreadException(String message) {
        super(message);
    }
}
