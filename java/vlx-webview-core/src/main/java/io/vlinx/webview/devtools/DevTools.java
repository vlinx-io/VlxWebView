package io.vlinx.webview.devtools;

import io.vlinx.webview.Browser;
import java.util.Optional;

/**
 * Developer Tools controller for a {@link Browser}, obtained via {@code browser.devTools()}.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.devtools.DevTools}.
 */
public interface DevTools {

    /** Returns the {@link Browser} instance associated with this DevTools controller. */
    Browser browser();

    /**
     * Returns the frontend URL for inspecting this page from another browser when a remote
     * debugging port ({@code BrowserOptions.Builder.devToolsPort}) is enabled, or empty otherwise.
     */
    Optional<String> remoteDebuggingUrl();

    /** Opens a native DevTools window and returns once the host has opened it. */
    void show();

    /** Closes the native DevTools window if open; does nothing otherwise. */
    void hide();
}
