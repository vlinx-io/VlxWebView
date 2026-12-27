package io.vlinx.webview.plugin;

import io.vlinx.webview.protocol.BodyWriter;
import io.vlinx.webview.protocol.HostChannel;
import io.vlinx.webview.protocol.MessageType;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * Controls the browser's built-in PDF viewer, obtained via {@code browser.pdfViewer()}.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.plugin.PluginSettings}.
 *
 * <p>When enabled, PDF documents render inline inside the page; when disabled, navigating to a PDF triggers
 * a file download instead (use alongside {@code browser.downloads()}, otherwise downloads are canceled by default).
 *
 * <p>Backed by the Chromium preference {@code plugins.always_open_pdf_externally} applied via
 * CEF's {@code CefRequestContext::SetPreference}.
 *
 * <h2>Scope Compared to JxBrowser's {@code plugin} Package</h2>
 *
 * <p>JxBrowser also exposes {@code Plugins.list()} and {@code AllowPluginCallback}.
 * <b>Neither has a counterpart in CEF 151</b> because NPAPI and PPAPI have been completely removed from Chromium.
 * The built-in PDF viewer managed by this class is the only remaining plugin capability in modern Chromium.
 */
public final class PdfViewer {

    private final HostChannel channel;
    private volatile boolean enabled = true;

    public PdfViewer(HostChannel channel) {
        this.channel = channel;
    }

    /** Returns whether the built-in PDF viewer is enabled ({@code true} by default). */
    public boolean isEnabled() {
        return enabled;
    }

    public CompletableFuture<Void> enable() {
        return setEnabled(true);
    }

    /** Disables the built-in PDF viewer so subsequent PDFs are treated as downloads instead of rendering inline. */
    public CompletableFuture<Void> disable() {
        return setEnabled(false);
    }

    private CompletableFuture<Void> setEnabled(boolean value) {
        byte[] body = new BodyWriter().u8(value ? 1 : 0).toBytes();
        return channel.send(MessageType.PDF_VIEWER, body).thenAccept(response -> {
            if (response.type() == MessageType.ERROR) {
                throw new CompletionException(
                        new IOException("Host error: " + response.reader().string()));
            }
            enabled = value;
        });
    }
}
