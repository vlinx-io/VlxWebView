package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.browser.callback.PrintCallback;
import io.vlinx.webview.browser.callback.PrintHtmlCallback;
import io.vlinx.webview.print.Orientation;
import io.vlinx.webview.print.PageMargins;
import io.vlinx.webview.print.PageRange;
import io.vlinx.webview.print.PagesPerSheet;
import io.vlinx.webview.print.PaperSize;
import io.vlinx.webview.print.PdfPrinter;
import io.vlinx.webview.print.PrintJob;
import io.vlinx.webview.print.Printers;
import io.vlinx.webview.print.Scaling;
import io.vlinx.webview.print.SystemPrinter;
import io.vlinx.webview.print.event.PageCountUpdated;
import io.vlinx.webview.print.event.PrintCompleted;
import java.awt.image.BufferedImage;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import javax.imageio.ImageIO;

/**
 * window.print() through PrintCallback and PrintHtmlCallback to the "Save as PDF" printer. The PDFs are checked with
 * poppler (pdfinfo, pdftotext, pdftoppm). System printers are only listed: nothing is ever sent to them.
 * Argument: a scratch directory for the PDFs.
 */
public final class PrintAcceptance {
    private static int checks;
    private static Browser browser;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean throwsType(Class<? extends Throwable> type, Runnable action) {
        try { action.run(); return false; } catch (RuntimeException e) { return type.isInstance(e); }
    }

    private static String js(String script) {
        Object value = browser.mainFrame().orElseThrow().executeJavaScript(script);
        return String.valueOf(value);
    }

    private static String run(String... command) throws Exception {
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        builder.environment().put("LC_ALL", "C");   // lpstat answers in the machine's language otherwise
        Process process = builder.start();
        String out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (!process.waitFor(30, TimeUnit.SECONDS) || process.exitValue() != 0) throw new IllegalStateException(String.join(" ", command) + ": " + out);
        return out;
    }

    private static String info(Path pdf, String key) throws Exception {
        for (String line : run("pdfinfo", pdf.toString()).split("\n")) {
            if (line.startsWith(key + ":")) return line.substring(key.length() + 1).strip();
        }
        return "";
    }

    /** "842 x 595 pts (A4)" -> "842x595" */
    private static String pageSize(Path pdf) throws Exception {
        String[] parts = info(pdf, "Page size").split("\\s+");
        return Math.round(Double.parseDouble(parts[0])) + "x" + Math.round(Double.parseDouble(parts[2]));
    }

    /** RGB of the centre of page 1, rendered at a low resolution. */
    private static String centre(Path pdf, Path dir) throws Exception {
        return pixel(pdf, dir, false);
    }

    /** RGB near the top-left corner of page 1 (inside where the default margin would be). */
    private static boolean near(String rgb, int r, int g, int b) {
        String[] c = rgb.split(",");
        return Math.abs(Integer.parseInt(c[0]) - r) <= 3 && Math.abs(Integer.parseInt(c[1]) - g) <= 3 && Math.abs(Integer.parseInt(c[2]) - b) <= 3;
    }

    private static String corner(Path pdf, Path dir) throws Exception {
        return pixel(pdf, dir, true);
    }

    private static String pixel(Path pdf, Path dir, boolean corner) throws Exception {
        Path prefix = dir.resolve("render-" + pdf.getFileName());
        run("pdftoppm", "-r", "20", "-f", "1", "-l", "1", "-singlefile", "-png", pdf.toString(), prefix.toString());
        BufferedImage image = ImageIO.read(prefix.resolveSibling(prefix.getFileName() + ".png").toFile());
        int rgb = corner ? image.getRGB(2, 2) : image.getRGB(image.getWidth() / 2, image.getHeight() / 2);
        return ((rgb >> 16) & 255) + "," + ((rgb >> 8) & 255) + "," + (rgb & 255);
    }

    /** One window.print() answered with print(), then the given setup on the PDF printer's job. */
    private static final class Outcome {
        final CompletableFuture<Boolean> completed = new CompletableFuture<>();
        final List<Integer> pageCounts = new ArrayList<>();
        Printers<PdfPrinter.HtmlSettings, SystemPrinter.HtmlSettings> printers;
        PrintJob<PdfPrinter.HtmlSettings> job;
    }

    private static Outcome printPdf(Consumer<PdfPrinter.HtmlSettings> setup) throws Exception {
        Outcome outcome = new Outcome();
        browser.set(PrintCallback.class, (params, tell) -> tell.print());
        browser.set(PrintHtmlCallback.class, (params, tell) -> {
            outcome.printers = params.printers();
            PdfPrinter<PdfPrinter.HtmlSettings> printer = params.printers().pdfPrinter();
            outcome.job = printer.printJob();
            outcome.job.on(PageCountUpdated.class, event -> outcome.pageCounts.add(event.pageCount()));
            outcome.job.on(PrintCompleted.class, event -> outcome.completed.complete(event.isSuccess()));
            setup.accept(outcome.job.settings());
            tell.proceed(printer);
        });
        browser.executeJavaScript("window.print()");
        outcome.completed.get(30, TimeUnit.SECONDS);
        return outcome;
    }

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        Files.createDirectories(dir);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String page = path.equals("/tall")
                    ? "<!doctype html><body style='margin:0'><div style='height:6000px;background:linear-gradient(#fff,#ccc)'>tall</div>"
                    : "<!doctype html><title>Print me</title><body style='margin:0;background:#f00'>"
                    + "<div style='page-break-after:always'>Section one</div><div style='page-break-after:always'>Section two</div>"
                    + "<div style='page-break-after:always'>Section three</div><div>Section four</div>";
            byte[] bytes = page.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(800, 600).build());
        try {
            browser.navigation().loadUrlAndWait(base + "/");
            check("no PrintCallback: window.print is the engine's own", js("String(window.print)").contains("[native code]")
                    && js("typeof window.__vlxOriginalPrint").equals("undefined"));

            AtomicInteger asked = new AtomicInteger();
            AtomicInteger htmlAsked = new AtomicInteger();
            CompletableFuture<Void> cancelled = new CompletableFuture<>();
            browser.set(PrintHtmlCallback.class, (params, tell) -> { htmlAsked.incrementAndGet(); tell.cancel(); });
            browser.set(PrintCallback.class, (params, tell) -> {
                asked.incrementAndGet();
                tell.cancel();
                cancelled.complete(null);
            });
            boolean hooked = false;
            for (int i = 0; i < 40 && !hooked; i++) { hooked = js("typeof window.__vlxOriginalPrint").equals("function"); if (!hooked) Thread.sleep(50); }
            check("setting PrintCallback hooks window.print on the page already loaded", hooked);
            browser.executeJavaScript("window.print()");
            cancelled.get(10, TimeUnit.SECONDS);
            Thread.sleep(500);
            check("window.print() asks PrintCallback; cancel() stops there", asked.get() == 1 && htmlAsked.get() == 0);

            browser.navigation().loadUrlAndWait(base + "/");
            check("the hook is injected into new documents too", js("typeof window.__vlxOriginalPrint").equals("function")
                    && !js("String(window.print)").contains("[native code]"));

            CompletableFuture<Void> reply = new CompletableFuture<>();
            browser.set(PrintCallback.class, (params, tell) -> {
                tell.cancel();
                reply.complete(null);
                try { tell.print(); reply.obtrudeException(new AssertionError("second reply accepted")); } catch (IllegalStateException expected) { }
            });
            browser.executeJavaScript("window.print()");
            reply.get(10, TimeUnit.SECONDS);
            check("PrintCallback.Action answers once", !reply.isCompletedExceptionally());

            CompletableFuture<Void> htmlCancelled = new CompletableFuture<>();
            Path never = dir.resolve("never.pdf");
            browser.set(PrintCallback.class, (params, tell) -> tell.print());
            browser.set(PrintHtmlCallback.class, (params, tell) -> {
                params.printers().pdfPrinter().printJob().settings().pdfFilePath(never).apply();
                tell.cancel();
                htmlCancelled.complete(null);
            });
            browser.executeJavaScript("window.print()");
            htmlCancelled.get(10, TimeUnit.SECONDS);
            Thread.sleep(1500);
            check("print() then PrintHtmlCallback.cancel(): nothing is printed", !Files.exists(never));

            CompletableFuture<Void> thrown = new CompletableFuture<>();
            browser.set(PrintHtmlCallback.class, (params, tell) -> {
                params.printers().pdfPrinter().printJob().settings().pdfFilePath(never).apply();
                thrown.complete(null);
                throw new IllegalStateException("callback failure");
            });
            browser.executeJavaScript("window.print()");
            thrown.get(10, TimeUnit.SECONDS);
            Thread.sleep(1500);
            check("a PrintHtmlCallback that throws counts as cancel()", !Files.exists(never));

            Path plain = dir.resolve("plain.pdf");
            Outcome first = printPdf(settings -> settings.pdfFilePath(plain).apply());
            String pages = info(plain, "Pages");
            System.out.println("OBSERVED plain: pages " + pages + " size " + pageSize(plain) + " counts " + first.pageCounts + " centre " + centre(plain, dir));
            check("proceed(pdfPrinter): PrintCompleted(true) and the file is written", first.completed.join() && Files.size(plain) > 0);
            check("PageCountUpdated reports the PDF's page count", first.pageCounts.equals(List.of(Integer.parseInt(pages))) && pages.equals("4"));
            check("defaults: Letter portrait", pageSize(plain).equals("612x792"));
            check("defaults: backgrounds are not printed", centre(plain, dir).equals("255,255,255"));
            check("defaults: no header or footer", !run("pdftotext", plain.toString(), "-").contains("Print me"));

            var pdf = first.printers.pdfPrinter();
            check("the PDF printer's names", pdf.deviceName().equals("Save as PDF") && pdf.printerName().equals("Save as PDF"));
            check("printJob() is the same job each time; settings() reads back", pdf.printJob() == first.job
                    && first.job.settings().pdfFilePath().equals(java.util.Optional.of(plain)));

            boolean windows = System.getProperty("os.name").startsWith("Windows");
            List<String> names = new ArrayList<>();
            String defaultName;
            if (windows) {
                // no CUPS: the printers Windows has, from WMI
                for (String line : run("powershell", "-NoProfile", "-Command",
                        "Get-CimInstance Win32_Printer | ForEach-Object { $_.Name }").split("\r?\n")) {
                    if (!line.isBlank()) names.add(line.strip());
                }
                defaultName = run("powershell", "-NoProfile", "-Command",
                        "Get-CimInstance Win32_Printer -Filter 'Default=True' | ForEach-Object { $_.Name }").strip();
            } else {
                String lpstat = run("lpstat", "-p");
                for (String line : lpstat.split("\n")) if (line.startsWith("printer ")) names.add(line.split(" ")[1]);
                String answer = run("lpstat", "-d").strip();
                defaultName = answer.startsWith("no system default destination") ? "" : answer.replaceFirst("(?s).*:", "").strip();
            }
            List<String> listed = first.printers.list().stream().map(SystemPrinter::deviceName).toList();
            System.out.println("OBSERVED system printers " + listed + " default " + first.printers.defaultPrinter().map(SystemPrinter::deviceName));
            check("printers().list() is the system's printer queues", windows
                    ? new java.util.TreeSet<>(listed).equals(new java.util.TreeSet<>(names)) : listed.equals(names));
            check("printers().defaultPrinter() is the system default", first.printers.defaultPrinter().map(SystemPrinter::deviceName)
                    .equals(java.util.Optional.of(defaultName).filter(n -> !n.isEmpty())));
            for (SystemPrinter<SystemPrinter.HtmlSettings> printer : first.printers.list()) {
                // CUPS: the queue's description; Windows has no separate description, the name is shown
                String description = windows ? "" : run("lpstat", "-l", "-p", printer.deviceName()).lines().map(String::strip)
                        .filter(l -> l.startsWith("Description:")).map(l -> l.substring("Description:".length()).strip()).findFirst().orElse("");
                System.out.println("OBSERVED " + printer.deviceName() + " printerName '" + printer.printerName() + "'");
                check("system printerName() is the queue's description: " + printer.deviceName(),
                        printer.printerName().equals(description.isEmpty() ? printer.deviceName() : description));
            }

            Path laid = dir.resolve("laid.pdf");
            printPdf(settings -> settings.pdfFilePath(laid).paperSize(PaperSize.ISO_A4).orientation(Orientation.LANDSCAPE)
                    .pageRanges(PageRange.of(2, 3)).enablePrintingBackgrounds().apply());
            System.out.println("OBSERVED laid: pages " + info(laid, "Pages") + " size " + pageSize(laid) + " centre " + centre(laid, dir));
            String[] a4 = pageSize(laid).split("x");
            check("paperSize + orientation: A4 landscape (842 x 595 pt, within 1 pt)", Math.abs(Integer.parseInt(a4[0]) - 842) <= 1
                    && Math.abs(Integer.parseInt(a4[1]) - 595) <= 1);
            check("pageRanges: only pages 2-3", info(laid, "Pages").equals("2") && run("pdftotext", laid.toString(), "-").contains("Section two")
                    && !run("pdftotext", laid.toString(), "-").contains("Section one"));
            check("enablePrintingBackgrounds: the red page background is printed", centre(laid, dir).equals("255,0,0"));

            Path edge = dir.resolve("edge.pdf");
            printPdf(settings -> settings.pdfFilePath(edge).pageMargins(PageMargins.none()).enablePrintingBackgrounds().apply());
            System.out.println("OBSERVED corner: default margins " + corner(laid, dir) + ", no margins " + corner(edge, dir));
            // the corner pixel of a rasterized page can come out a shade off (254,0,0) from anti-aliasing
            check("pageMargins: none() prints to the paper edge, the default leaves a margin", near(corner(edge, dir), 255, 0, 0)
                    && near(corner(laid, dir), 255, 255, 255));

            Path framed = dir.resolve("framed.pdf");
            printPdf(settings -> settings.pdfFilePath(framed).enablePrintingHeaderFooter()
                    .header("<div style='font-size:12px;width:100%;text-align:center'>HEAD-MARK</div>")
                    .footer("<div style='font-size:12px;width:100%;text-align:center'>FOOT-MARK</div>").apply());
            String framedText = run("pdftotext", framed.toString(), "-");
            check("header / footer templates are printed", framedText.contains("HEAD-MARK") && framedText.contains("FOOT-MARK"));

            Path toggled = dir.resolve("toggled.pdf");
            java.util.Map<String, Object> readBack = new java.util.concurrent.ConcurrentHashMap<>();
            printPdf(settings -> {
                settings.pdfFilePath(toggled).paperSize(PaperSize.ISO_A4).orientation(Orientation.LANDSCAPE)
                        .pageRanges(java.util.Set.of(PageRange.of(1, 1), PageRange.of(3, 3))).pageMargins(PageMargins.none())
                        .scaling(Scaling.custom(80)).header("<span>HEAD-OFF</span>").footer("<span>FOOT-OFF</span>")
                        .enablePrintingBackgrounds().disablePrintingBackgrounds()
                        .enablePrintingHeaderFooter().disablePrintingHeaderFooter();
                readBack.put("paperSize", settings.paperSize());
                readBack.put("orientation", settings.orientation());
                readBack.put("pageRanges", settings.pageRanges());
                readBack.put("pageMargins", settings.pageMargins());
                readBack.put("scaling", settings.scaling());
                readBack.put("header", settings.header());
                readBack.put("footer", settings.footer());
                readBack.put("backgrounds", settings.isPrintingBackgroundsEnabled());
                readBack.put("headerFooter", settings.isPrintingHeaderFooterEnabled());
                readBack.put("rangesNull", throwsType(NullPointerException.class, () -> settings.pageRanges((java.util.Set<PageRange>) null)));
                readBack.put("rangesImmutable", throwsType(UnsupportedOperationException.class, () -> settings.pageRanges().add(PageRange.of(2, 2))));
                settings.apply();
            });
            String toggledText = run("pdftotext", toggled.toString(), "-");
            System.out.println("OBSERVED toggled: pages " + info(toggled, "Pages") + " size " + pageSize(toggled) + " centre " + centre(toggled, dir)
                    + " read back " + readBack);
            check("getters read back what was set: paperSize, orientation, pageMargins, scaling, header, footer",
                    readBack.get("paperSize") == PaperSize.ISO_A4 && readBack.get("orientation") == Orientation.LANDSCAPE
                            && readBack.get("pageMargins") == PageMargins.none()
                            && readBack.get("scaling") instanceof Scaling.CustomScaling custom && custom.scaleFactor() == 80
                            && "<span>HEAD-OFF</span>".equals(readBack.get("header")) && "<span>FOOT-OFF</span>".equals(readBack.get("footer")));
            check("pageRanges(Set): reads back, rejects null, is immutable; only pages 1 and 3 are printed",
                    java.util.Set.of(PageRange.of(1, 1), PageRange.of(3, 3)).equals(readBack.get("pageRanges"))
                            && Boolean.TRUE.equals(readBack.get("rangesNull")) && Boolean.TRUE.equals(readBack.get("rangesImmutable"))
                            && info(toggled, "Pages").equals("2") && toggledText.contains("Section one") && toggledText.contains("Section three")
                            && !toggledText.contains("Section two"));
            check("disablePrintingBackgrounds after enabling: isPrintingBackgroundsEnabled false, no red background",
                    Boolean.FALSE.equals(readBack.get("backgrounds")) && centre(toggled, dir).equals("255,255,255"));
            check("disablePrintingHeaderFooter after enabling: isPrintingHeaderFooterEnabled false, no header or footer text",
                    Boolean.FALSE.equals(readBack.get("headerFooter")) && !toggledText.contains("HEAD-OFF") && !toggledText.contains("FOOT-OFF"));

            Path unapplied = dir.resolve("unapplied.pdf");
            Outcome noApply = printPdf(settings -> settings.pdfFilePath(unapplied));
            check("settings not apply()-ed do not take effect: no file path, PrintCompleted(false)", !noApply.completed.join()
                    && !Files.exists(unapplied) && noApply.pageCounts.isEmpty());

            browser.navigation().loadUrlAndWait(base + "/tall");
            Path full = dir.resolve("full.pdf");
            Path half = dir.resolve("half.pdf");
            printPdf(settings -> settings.pdfFilePath(full).pageMargins(PageMargins.none()).apply());
            printPdf(settings -> settings.pdfFilePath(half).pageMargins(PageMargins.none()).scaling(Scaling.custom(50)).apply());
            System.out.println("OBSERVED tall: 100% " + info(full, "Pages") + " pages, 50% " + info(half, "Pages") + " pages");
            check("scaling(50%): about half the pages", Integer.parseInt(info(half, "Pages")) * 2 <= Integer.parseInt(info(full, "Pages")) + 1
                    && Integer.parseInt(info(half, "Pages")) < Integer.parseInt(info(full, "Pages")));

            PdfPrinter.HtmlSettings s = noApply.job.settings();
            check("pagesPerSheet: ONE is accepted, others are refused", s.pagesPerSheet(PagesPerSheet.ONE).pagesPerSheet() == PagesPerSheet.ONE
                    && throwsType(UnsupportedOperationException.class, () -> s.pagesPerSheet(PagesPerSheet.TWO)));
            check("enablePrintingSelectionOnly is refused", throwsType(UnsupportedOperationException.class, s::enablePrintingSelectionOnly)
                    && !s.isPrintingSelectionOnlyEnabled());

            browser.remove(PrintCallback.class);
            boolean restored = false;
            browser.navigation().loadUrlAndWait(base + "/");
            restored = js("String(window.print)").contains("[native code]");
            check("removing PrintCallback leaves new documents alone", restored);
        } finally {
            browser.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
