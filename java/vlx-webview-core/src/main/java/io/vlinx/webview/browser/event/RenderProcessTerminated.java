package io.vlinx.webview.browser.event;

/**
 * Indicates that the page's render process has terminated (e.g., due to a crash, being killed, or out-of-memory).
 * The host process remains alive, and navigating again recovers the page.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.browser.event.RenderProcessTerminated}.
 */
public interface RenderProcessTerminated extends BrowserEvent {

    /** Returns the process exit code reported by the engine. */
    int exitCode();

    /** Returns the reason why the render process terminated. */
    io.vlinx.webview.browser.event.TerminationStatus status();
}
