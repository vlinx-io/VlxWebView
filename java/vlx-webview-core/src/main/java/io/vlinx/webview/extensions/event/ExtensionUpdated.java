package io.vlinx.webview.extensions.event;

/** Fired when an extension with an already-installed ID is reinstalled/updated. */
public interface ExtensionUpdated extends ExtensionsEvent {

    /** The updated extension metadata (reflecting the new version, etc.). */
    io.vlinx.webview.extensions.Extension extension();
}
