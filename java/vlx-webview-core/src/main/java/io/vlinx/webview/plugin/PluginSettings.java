package io.vlinx.webview.plugin;

import io.vlinx.webview.protocol.BodyWriter;
import io.vlinx.webview.protocol.HostChannel;
import io.vlinx.webview.protocol.MessageType;
import io.vlinx.webview.protocol.SyncWait;
import java.io.IOException;
import java.util.concurrent.CompletionException;
import java.util.function.BooleanSupplier;

/**
 * Profile-scoped plugin settings controlling whether the built-in PDF viewer is enabled.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.plugin.PluginSettings}, obtained via
 * {@code profile.plugins().settings()}.
 *
 * <p>Reads and writes the profile preference {@code plugins.always_open_pdf_externally}, shared across all
 * browsers using the profile; changes take effect for subsequently loaded PDFs.
 */
public final class PluginSettings {

    private static final String PREFERENCE = "plugins.always_open_pdf_externally";

    private final HostChannel channel;
    private final io.vlinx.webview.net.Network network;
    private final BooleanSupplier mustNotBlock;

    /** <b>Internal use only</b>: constructed by the engine profile's service channel. */
    public PluginSettings(HostChannel channel, io.vlinx.webview.net.Network network, BooleanSupplier mustNotBlock) {
        this.channel = channel;
        this.network = network;
        this.mustNotBlock = mustNotBlock;
    }

    /** Enables the built-in PDF viewer so PDFs render inline inside pages (enabled by default). */
    public void enablePdfViewer() {
        set(true);
    }

    /** Disables the built-in PDF viewer so subsequently opened PDFs are downloaded instead of rendered inline. */
    public void disablePdfViewer() {
        set(false);
    }

    /** Returns whether the built-in PDF viewer is enabled according to the current profile preference. */
    public boolean isPdfViewerEnabled() {
        String externally = SyncWait.await(network.preferenceValue(PREFERENCE), mustNotBlock, "read PDF viewer setting");
        return !"true".equals(externally);
    }

    private void set(boolean enabled) {
        SyncWait.await(channel.send(MessageType.PDF_VIEWER, new BodyWriter().u8(enabled ? 1 : 0).toBytes())
                .thenAccept(response -> {
                    if (response.type() == MessageType.ERROR) {
                        throw new CompletionException(new IOException("Host error: " + response.reader().string()));
                    }
                }), mustNotBlock, enabled ? "enable PDF viewer" : "disable PDF viewer");
    }
}
