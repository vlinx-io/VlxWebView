package io.vlinx.webview.print;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;

/**
 * A system print queue. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.print.SystemPrintQueue}.
 *
 * <h2>How System Printing Works</h2>
 *
 * <p><b>Bypasses Chromium's native print dialog pipeline and submits directly to the OS print queue.</b>
 * The page is first rendered to a temporary PDF via {@link PdfPrintEngine}, then submitted to the
 * printer using the CUPS {@code lp} command, after which the temporary file is deleted.
 *
 * <p>Why this approach is necessary: CEF's {@code CefPrintHandler} (which intercepts print jobs,
 * selects a target printer, and configures copies/duplex programmatically) <b>is only available on Linux</b>
 * -- as noted directly in {@code cef_client.h}: "Return the handler for printing on Linux".
 * On other platforms, {@code CefBrowserHost::Print()} invokes the OS native print dialog directly,
 * which cannot be displayed under off-screen rendering where no native window exists. Thus on macOS
 * there is no alternative native CEF path.
 *
 * <p>Trade-offs of this design:
 *
 * <ul>
 *   <li>Requires CUPS on the host machine (pre-installed on macOS and most Linux distributions);</li>
 *   <li>Copies, duplex mode, and color model are passed to the printer via {@code lp -o}
 *       rather than through Chromium's print settings;</li>
 *   <li>The job is considered complete once accepted by CUPS -- <b>physical paper delivery is not tracked</b>.</li>
 * </ul>
 */
public final class SystemPrintQueue {

    private final PdfPrintEngine pdfPrinter;
    private final String deviceName;
    private final String description;
    private final boolean isDefault;

    SystemPrintQueue(PdfPrintEngine pdfPrinter, String deviceName, String description,
                  boolean isDefault) {
        this.pdfPrinter = pdfPrinter;
        this.deviceName = deviceName;
        this.description = description;
        this.isDefault = isDefault;
    }

    /**
     * Queries the capabilities supported by this printer. Queries CUPS ({@code lpoptions -p <queue> -l})
     * on macOS and Linux, or PowerShell's {@code Get-PrintConfiguration} on Windows. Falls back to
     * empty capability sets (with simplex duplexing) and max copies of 999 when unavailable.
     */
    public Capabilities capabilities() {
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        return os.contains("win") ? windowsCapabilities() : cupsCapabilities();
    }

    private Capabilities cupsCapabilities() {
        String output = PrintDevices.run("lpoptions", "-p", deviceName, "-l");
        java.util.Set<DuplexMode> duplex = new java.util.LinkedHashSet<>();
        java.util.Set<PaperSize> papers = new java.util.LinkedHashSet<>();
        java.util.Set<ColorModel> colors = new java.util.LinkedHashSet<>();
        boolean collate = false;
        for (String line : output.split("\n")) {
            int colon = line.indexOf(':');
            int slash = line.indexOf('/');
            if (colon < 0) {
                continue;
            }
            String key = (slash > 0 && slash < colon ? line.substring(0, slash) : line.substring(0, colon)).trim();
            String[] choices = line.substring(colon + 1).trim().split("\\s+");
            for (String raw : choices) {
                String choice = raw.startsWith("*") ? raw.substring(1) : raw;
                switch (key) {
                    case "Duplex" -> {
                        if (choice.equalsIgnoreCase("None")) {
                            duplex.add(DuplexMode.SIMPLEX);
                        } else if (choice.equalsIgnoreCase("DuplexNoTumble")) {
                            duplex.add(DuplexMode.LONG_EDGE);
                        } else if (choice.equalsIgnoreCase("DuplexTumble")) {
                            duplex.add(DuplexMode.SHORT_EDGE);
                        }
                    }
                    case "PageSize", "PageRegion" -> PaperSize.values().stream()
                            .filter(size -> size.name().map(name -> name.equalsIgnoreCase(choice)).orElse(false))
                            .findFirst().ifPresent(papers::add);
                    case "ColorModel" -> {
                        if (choice.equalsIgnoreCase("Gray") || choice.equalsIgnoreCase("Grayscale")
                                || choice.equalsIgnoreCase("Black")) {
                            colors.add(ColorModel.GRAY);
                        } else {
                            colors.add(ColorModel.COLOR);
                        }
                    }
                    case "Collate" -> collate = true;
                    default -> {
                    }
                }
            }
        }
        if (duplex.isEmpty()) {
            duplex.add(DuplexMode.SIMPLEX);
        }
        return new Capabilities(collate, 999, duplex, papers, colors);
    }

    private Capabilities windowsCapabilities() {
        String output = PrintDevices.run("powershell", "-NoProfile", "-Command",
                "Get-PrintConfiguration -PrinterName '" + deviceName.replace("'", "''")
                        + "' | Select-Object Collate,DuplexingMode,Color,PaperSize | ConvertTo-Json -Compress");
        java.util.Set<DuplexMode> duplex = new java.util.LinkedHashSet<>();
        java.util.Set<PaperSize> papers = new java.util.LinkedHashSet<>();
        java.util.Set<ColorModel> colors = new java.util.LinkedHashSet<>();
        boolean collate = false;
        try {
            Object parsed = io.vlinx.webview.Json.parse(output.trim());
            if (parsed instanceof java.util.Map<?, ?> map) {
                collate = Boolean.TRUE.equals(map.get("Collate"));
                String mode = String.valueOf(map.get("DuplexingMode"));
                duplex.add(DuplexMode.SIMPLEX);
                if (mode.contains("Long")) {
                    duplex.add(DuplexMode.LONG_EDGE);
                } else if (mode.contains("Short")) {
                    duplex.add(DuplexMode.SHORT_EDGE);
                }
                colors.add(Boolean.TRUE.equals(map.get("Color")) ? ColorModel.COLOR
                        : ColorModel.GRAY);
                String paper = String.valueOf(map.get("PaperSize"));
                PaperSize.values().stream().filter(size -> size.name().map(name -> name.equalsIgnoreCase(paper)).orElse(false))
                        .findFirst().ifPresent(papers::add);
            }
        } catch (RuntimeException ignored) {
            // Fall back to empty defaults if querying fails
        }
        if (duplex.isEmpty()) {
            duplex.add(DuplexMode.SIMPLEX);
        }
        return new Capabilities(collate, 999, duplex, papers, colors);
    }

    /** Returns the CUPS queue name (the destination name passed to {@code lp -d}). */
    public String deviceName() {
        return deviceName;
    }

    /** Returns the status description of this printer, as reported by {@code lpstat} (or job-acceptance state on Windows). */
    public String description() {
        return description;
    }

    /** Returns whether this printer is the system default printer. */
    public boolean isDefault() {
        return isDefault;
    }

    /** Prints one copy using default layout and job options. */
    public CompletableFuture<Void> print() {
        return print(PageLayout.defaults(), PrintJobOptions.defaults());
    }

    public CompletableFuture<Void> print(PageLayout settings) {
        return print(settings, PrintJobOptions.defaults());
    }

    /**
     * Prints silently without showing any dialog.
     *
     * <p>The returned future completes <b>once the job has been submitted to CUPS</b>,
     * not when physical pages finish printing.
     *
     * @param settings page layout settings (paper size, orientation, margins, headers/footers, etc.)
     * @param options  printer output options (copies, duplex mode, grayscale, collation)
     */
    public CompletableFuture<Void> print(PageLayout settings, PrintJobOptions options) {
        Path pdf;
        try {
            pdf = Files.createTempFile("vlx-webview-print-", ".pdf");
        } catch (IOException e) {
            return CompletableFuture.failedFuture(e);
        }
        return pdfPrinter.print(pdf, settings)
                .thenRun(() -> submit(pdf, options))
                .whenComplete((ignored, error) -> {
                    try {
                        Files.deleteIfExists(pdf);
                    } catch (IOException e) {
                        System.err.println("[vlx-webview] Failed to delete temporary print file " + pdf + ": " + e);
                    }
                });
    }

    private void submit(Path pdf, PrintJobOptions options) {
        if (System.getProperty("os.name", "").toLowerCase().contains("win")) {
            // Windows has no lp command, and Java's built-in print service API does not accept raw PDFs
            // without rendering each page manually; fail explicitly rather than silently pretending to print.
            throw new CompletionException(new IOException(
                    "Sending PDFs to a system printer is not yet implemented on Windows; use pdfPrinter() to print to a file instead"));
        }
        List<String> command = new ArrayList<>();
        command.add("lp");
        command.add("-d");
        command.add(deviceName);
        command.add("-n");
        command.add(String.valueOf(Math.max(1, options.copies())));
        if (options.duplex() != PrintJobOptions.Duplex.SIMPLEX) {
            command.add("-o");
            command.add("sides=" + switch (options.duplex()) {
                case LONG_EDGE -> "two-sided-long-edge";
                case SHORT_EDGE -> "two-sided-short-edge";
                case SIMPLEX -> "one-sided";
            });
        }
        if (!options.grayscale()) {
            command.add("-o");
            command.add("ColorModel=RGB");
        } else {
            command.add("-o");
            command.add("ColorModel=Gray");
        }
        if (options.collate()) {
            command.add("-o");
            command.add("collate=true");
        }
        command.add(pdf.toString());

        try {
            Process process = new ProcessBuilder(command)
                    .redirectErrorStream(true)
                    .start();
            String output = new String(process.getInputStream().readAllBytes());
            if (!process.waitFor(30, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new IOException("lp command timed out after 30 seconds and was terminated");
            }
            if (process.exitValue() != 0) {
                throw new IOException("lp command exited with code " + process.exitValue() + ": "
                        + output.strip());
            }
        } catch (IOException e) {
            throw new CompletionException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CompletionException(e);
        }
    }

    @Override
    public String toString() {
        return deviceName + (isDefault ? " (default)" : "");
    }
}
