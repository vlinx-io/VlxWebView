package io.vlinx.webview.extensions.event;

/** Fired when a new extension (with a previously uninstalled ID) has been installed. */
public interface ExtensionInstalled extends ExtensionsEvent {

    /** The newly installed extension. */
    io.vlinx.webview.extensions.Extension extension();
}
