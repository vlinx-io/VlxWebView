package io.vlinx.webview.print;

import io.vlinx.webview.protocol.HostChannel;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import javax.print.PrintService;
import javax.print.PrintServiceLookup;
import javax.print.attribute.standard.PrinterIsAcceptingJobs;

/**
 * Entry point for printing functionality, obtained from {@code browser.printers()}.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.print.PrintDevices}.
 *
 * <h2>Two Printing Paths</h2>
 *
 * <p><b>Print to PDF</b> ({@link #pdfPrinter()}): Uses Chromium's built-in
 * {@code PrintToPDF}. Paper size, orientation, margins, scaling, page ranges,
 * and headers/footers are all configurable and executed entirely inside the engine.
 *
 * <p><b>Print to a system printer</b> ({@link #list()}): Renders to a temporary
 * PDF first and submits it to the system's CUPS queue; see {@link SystemPrintQueue}
 * for the rationale and trade-offs. On Windows, where CUPS is unavailable, printer
 * enumeration queries Java's built-in {@code javax.print}; submitting the generated
 * PDF to a Windows printer is not yet implemented (see {@link SystemPrintQueue#print}).
 *
 * <h2>Print Preview Is Intentionally Omitted</h2>
 *
 * <p>JxBrowser provides {@code showPrintPreview()}, which opens Chromium's native
 * print preview dialog. That requires a native top-level window and does not work
 * under off-screen rendering, so <b>this method is intentionally omitted</b> --
 * exposing a permanently broken API is worse than omitting it. To implement a
 * print preview, render to a PDF first and display it in a PDF viewer component.
 *
 * <p>For the same reason, <b>there is no method that invokes the engine's native
 * print dialog entry point</b>. On non-Linux platforms, {@code CefBrowserHost::Print()}
 * attempts to open the OS print dialog, which silently does nothing under off-screen
 * rendering (no error and no output). Use {@link #list()} to print to physical printers.
 */
public final class PrintDevices {

    private final PdfPrintEngine pdfPrinter;

    public PrintDevices(HostChannel channel) {
        this.pdfPrinter = new PdfPrintEngine(channel);
    }

    /** Returns the PDF print engine for printing to PDF files. */
    public PdfPrintEngine pdfPrinter() {
        return pdfPrinter;
    }

    /**
     * Returns the set of printers available for printing the current HTML page, matching
     * the printers passed to {@code PrintHtmlCallback}. Each call returns a fresh instance
     * with new {@link Printer#printJob()} instances for every printer.
     */
    public Printers<PdfPrinter.HtmlSettings, SystemPrinter.HtmlSettings> htmlPrinters() {
        return new PrintersImpl(this);
    }

    /**
     * Prints the current page using one of the printers obtained from {@link #htmlPrinters()},
     * applying the settings committed via {@code apply()} on its print job.
     * Results are delivered through the job's {@code PageCountUpdated} and {@code PrintCompleted} events.
     *
     * @throws IllegalArgumentException if the printer was not obtained from {@link #htmlPrinters()}
     */
    public java.util.concurrent.CompletableFuture<Void> start(Printer<?> printer) {
        if (printer instanceof PdfPrinterImpl pdf) return pdf.start();
        if (printer instanceof SystemPrinterImpl system) return system.start();
        throw new IllegalArgumentException("not a printer from htmlPrinters(): " + printer);
    }

    /**
     * Lists the printers configured on the system. Queries CUPS ({@code lpstat -p -d})
     * independently of the browser engine (or {@code javax.print} on Windows).
     *
     * <p>Returns an empty list if CUPS is unavailable or no printers are installed.
     */
    public List<SystemPrintQueue> list() {
        if (ON_WINDOWS) {
            return listOnWindows();
        }
        String printers = run("lpstat", "-p");
        String defaults = run("lpstat", "-d");
        String defaultName = "";
        int colon = defaults.indexOf(':');
        if (colon >= 0) {
            defaultName = defaults.substring(colon + 1).strip();
        }

        List<SystemPrintQueue> found = new ArrayList<>();
        for (String line : printers.split("\n")) {
            // Each line of "lpstat -p" looks like: "printer <name> is idle.  enabled since ..."
            if (!line.startsWith("printer ")) {
                continue;
            }
            String rest = line.substring("printer ".length());
            int space = rest.indexOf(' ');
            if (space <= 0) {
                continue;
            }
            String name = rest.substring(0, space);
            found.add(new SystemPrintQueue(pdfPrinter, name, rest.substring(space + 1).strip(),
                    name.equals(defaultName)));
        }
        return List.copyOf(found);
    }

    /**
     * Queries {@code javax.print} on Windows. Lists the devices shown under
     * Windows "Printers & scanners", including virtual printers such as
     * "Microsoft Print to PDF". Only job-acceptance status is available.
     */
    private List<SystemPrintQueue> listOnWindows() {
        PrintService defaultService = PrintServiceLookup.lookupDefaultPrintService();
        String defaultName = defaultService != null ? defaultService.getName() : "";
        List<SystemPrintQueue> found = new ArrayList<>();
        for (PrintService service : PrintServiceLookup.lookupPrintServices(null, null)) {
            PrinterIsAcceptingJobs accepting = service.getAttribute(PrinterIsAcceptingJobs.class);
            String description = accepting == PrinterIsAcceptingJobs.NOT_ACCEPTING_JOBS
                    ? "not accepting jobs" : "accepting jobs";
            found.add(new SystemPrintQueue(pdfPrinter, service.getName(), description,
                    service.getName().equals(defaultName)));
        }
        return List.copyOf(found);
    }

    private static final boolean ON_WINDOWS =
            System.getProperty("os.name", "").toLowerCase().contains("win");

    /** Returns the system default printer, or empty if no printers are configured. */
    public Optional<SystemPrintQueue> defaultPrinter() {
        return list().stream().filter(SystemPrintQueue::isDefault).findFirst();
    }

    /** Runs a command and returns its standard output, or an empty string if the command is missing or fails (treated by callers as "no printers"). */
    static String run(String... command) {
        try {
            Process process = new ProcessBuilder(command)
                    .redirectErrorStream(true)
                    .start();
            String output = new String(process.getInputStream().readAllBytes());
            if (!process.waitFor(10, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return "";
            }
            return process.exitValue() == 0 ? output : "";
        } catch (IOException e) {
            return "";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "";
        }
    }
}
