package io.vlinx.webview.extensions.event;

/** Fired when an extension has been uninstalled. */
public interface ExtensionUninstalled extends ExtensionsEvent {

    /** ID of the uninstalled extension. */
    String extensionId();
}
