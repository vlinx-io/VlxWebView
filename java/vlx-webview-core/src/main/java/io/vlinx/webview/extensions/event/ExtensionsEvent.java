package io.vlinx.webview.extensions.event;

/**
 * Common marker interface for extension lifecycle events (install, update, uninstall).
 * Subscribe via {@code extensions.on(ExtensionInstalled.class, e -> ...)}.
 */
public interface ExtensionsEvent {
}
