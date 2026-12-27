package io.vlinx.webview.print;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;

/** Implementation of the "Save as PDF" printer backed by the engine's {@code PrintToPDF}. Each print request uses a fresh instance and print job. */
final class PdfPrinterImpl implements PdfPrinter<PdfPrinter.HtmlSettings> {
    /** Printer name matching Chromium's built-in print preview destination. */
    static final String NAME = "Save as PDF";
    private static final Pattern PAGE = Pattern.compile("/Type\\s*/Page(?![a-zA-Z])");

    private final PdfPrintEngine engine;
    private final PdfHtmlSettingsImpl settings = new PdfHtmlSettingsImpl();
    private final PrintJobImpl<PdfPrinter.HtmlSettings> job = new PrintJobImpl<>(settings);

    PdfPrinterImpl(PdfPrintEngine engine) {
        this.engine = engine;
    }

    @Override public String deviceName() { return NAME; }

    @Override public String printerName() { return NAME; }

    /** Non-collated, 1 copy, simplex, all paper sizes, color. */
    @Override
    public Capabilities capabilities() {
        return new Capabilities(false, 1, Set.of(DuplexMode.SIMPLEX), Set.copyOf(PaperSize.values()), Set.of(ColorModel.COLOR));
    }

    @Override public PrintJob<PdfPrinter.HtmlSettings> printJob() { return job; }

    /** Prints using the settings committed via {@code apply()}, or defaults if {@code apply()} was not called; fails if no target file path is set. */
    CompletableFuture<Void> start() {
        SettingsState state = settings.state.applied ? settings.state : new SettingsState();
        Path target = state.pdfFilePath;
        if (target == null) {
            job.completed(false);
            return CompletableFuture.completedFuture(null);
        }
        return engine.print(target, state.layout()).handle((ok, error) -> {
            if (error == null) job.pageCount(countPages(target));
            job.completed(error == null);
            return null;
        });
    }

    /** Counts page objects in the generated PDF, returning 0 if the file cannot be read. */
    static int countPages(Path pdf) {
        try {
            return (int) PAGE.matcher(new String(Files.readAllBytes(pdf), StandardCharsets.ISO_8859_1)).results().count();
        } catch (IOException e) {
            return 0;
        }
    }
}
