package io.vlinx.webview.print;

import io.vlinx.webview.protocol.BodyWriter;
import io.vlinx.webview.protocol.HostChannel;
import io.vlinx.webview.protocol.MessageType;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * Prints the current web page directly to a PDF file.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.print.PdfPrintEngine}.
 *
 * <pre>{@code
 * browser.printers().pdfPrinter()
 *        .print(Path.of("/tmp/page.pdf"), PageLayout.defaults()
 *                .withPaperSize(PaperSize.A4)
 *                .withOrientation(Orientation.LANDSCAPE))
 *        .join();
 * }</pre>
 *
 * <p>Runs headlessly without showing any dialog; the returned future completes once the PDF file has been written.
 */
public final class PdfPrintEngine {

    private final HostChannel channel;

    public PdfPrintEngine(HostChannel channel) {
        this.channel = channel;
    }

    /** Prints the current page to {@code target} using {@link PageLayout#defaults()}. */
    public CompletableFuture<Void> print(Path target) {
        return print(target, PageLayout.defaults());
    }

    /**
     * Prints the current page to a PDF file.
     *
     * @param target   destination file path (its parent directory must already exist)
     * @param settings print layout settings
     */
    public CompletableFuture<Void> print(Path target, PageLayout settings) {
        return channel.send(MessageType.PRINT_PDF, encode(target, settings))
                .thenAccept(response -> {
                    if (response.type() == MessageType.ERROR) {
                        throw new CompletionException(
                                new IOException("Print failed: " + response.reader().string()));
                    }
                });
    }

    /**
     * Encodes print settings into the binary control message payload.
     * Field order matches the native host decoder 1:1 and must be kept in sync on both sides.
     *
     * <p>Custom point margins are divided by {@code 72.0} to convert to inches, while millimeter margins
     * retain micron precision; CEF's {@code cef_pdf_print_settings_t} expects margins in inches.
     */
    static byte[] encode(Path target, PageLayout settings) {
        PageMargins margins = settings.margins();
        return new BodyWriter()
                .string(target.toAbsolutePath().toString())
                .u8(settings.orientation() == Orientation.LANDSCAPE ? 1 : 0)
                .u8(settings.printBackgrounds() ? 1 : 0)
                .f64(settings.scale())
                .f64(settings.paperSize().widthInches())
                .f64(settings.paperSize().heightInches())
                .u8(settings.preferCssPageSize() ? 1 : 0)
                .i32(switch (margins.kind()) {
                    case DEFAULT -> 0;
                    case NONE -> 1;
                    case CUSTOM -> 2;
                })
                .f64(marginInches(margins, 0))
                .f64(marginInches(margins, 1))
                .f64(marginInches(margins, 2))
                .f64(marginInches(margins, 3))
                .string(settings.pageRanges())
                .u8(settings.printHeaderFooter() ? 1 : 0)
                .string(settings.headerTemplate())
                .string(settings.footerTemplate())
                .u8(settings.taggedPdf() ? 1 : 0)
                .u8(settings.documentOutline() ? 1 : 0)
                .toBytes();
    }

    private static double marginInches(PageMargins margins, int side) {
        if (margins instanceof PageMargins.CustomMargins custom) {
            return switch (side) {
                case 0 -> custom.top() / 72.0;
                case 1 -> custom.right() / 72.0;
                case 2 -> custom.bottom() / 72.0;
                case 3 -> custom.left() / 72.0;
                default -> throw new IllegalArgumentException("Unknown margin side");
            };
        }
        return ((FixedMarginsValue) margins).microns() / 25400.0;
    }
}
