package io.vlinx.webview.extensions;

/** Events fired when an extension is installed, updated, or uninstalled. Subscribe via {@link Extensions#addListener}. */
public sealed interface ExtensionEvent {

    record ExtensionInstalled(Extension extension) implements ExtensionEvent {
    }

    /** Fired when installing an extension whose ID is already installed (treated as an update). */
    record ExtensionUpdated(Extension extension) implements ExtensionEvent {
    }

    record ExtensionUninstalled(String extensionId) implements ExtensionEvent {
    }
}
