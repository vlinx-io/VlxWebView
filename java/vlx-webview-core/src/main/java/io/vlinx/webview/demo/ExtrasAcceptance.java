package io.vlinx.webview.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.profile.ProfilePreferences;
import io.vlinx.webview.profile.Profiles;
import io.vlinx.webview.profile.Profile;
import io.vlinx.webview.MissingDependencyException;
import io.vlinx.webview.WebRtcIpHandlingPolicy;
import io.vlinx.webview.Theme;
import io.vlinx.webview.SavePageType;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.BrowserSettings;
import io.vlinx.webview.EngineOptions;
import io.vlinx.webview.FrameBuffer;
import io.vlinx.webview.MouseButton;
import io.vlinx.webview.dialog.JsDialogRequest;
import io.vlinx.webview.dialog.JsDialogResponse;
import io.vlinx.webview.dialog.JsDialogType;
import io.vlinx.webview.frame.Frame;
import io.vlinx.webview.frame.WebStorage;
import io.vlinx.webview.download.Download;
import io.vlinx.webview.download.DownloadDecision;
import io.vlinx.webview.download.DownloadEvent;
import io.vlinx.webview.download.DownloadState;
import io.vlinx.webview.media.AudioEvent;
import io.vlinx.webview.media.MediaDevice;
import io.vlinx.webview.media.MediaDeviceType;
import io.vlinx.webview.menu.ContextMenu;
import io.vlinx.webview.menu.ContextMenuItem;
import io.vlinx.webview.menu.MenuChoice;
import io.vlinx.webview.menu.MenuCommands;
import io.vlinx.webview.print.Orientation;
import io.vlinx.webview.print.PageMargins;
import io.vlinx.webview.print.PaperSize;
import io.vlinx.webview.print.PageLayout;
import io.vlinx.webview.permission.PermissionRequest;
import io.vlinx.webview.permission.PermissionResponse;
import io.vlinx.webview.permission.PermissionType;
import io.vlinx.webview.search.FindOptions;
import io.vlinx.webview.search.FindResult;
import io.vlinx.webview.zoom.ZoomLevel;
import io.vlinx.webview.zoom.ZoomMode;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * Acceptance verification suite for peripheral browser APIs.
 *
 * <pre>
 * java -cp target/classes -Dvlxwebview.host=&lt;path to vlxhost&gt; \
 *      io.vlinx.webview.demo.ExtrasAcceptance
 * </pre>
 *
 * <p>Runs headless (verifying engine behavior rather than native window presentation). Exits with
 * code 0 when all checks pass, or 1 if any check fails.
 *
 * <p>All test pages are served in-process by {@link ExtrasTestServer} bound exclusively to
 * {@code 127.0.0.1}, with zero external network dependencies.
 */
public final class ExtrasAcceptance {

    private static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        Path host = BrowserOptions.defaultHostExecutable();
        if (host == null) {
            System.err.println("Host executable not found; specify via -Dvlxwebview.host=<path>");
            System.exit(2);
        }

        try (ExtrasTestServer server = new ExtrasTestServer()) {
            System.out.println("Local server started: " + server.base());
            Browser browser = launch(host, server.url("/"));
            try {
                checkZoom(browser, server);
                checkFind(browser, server);
                checkFullScreen(browser, server);
                checkCache(browser, server);
                checkPermission(browser, server);
                checkDownload(browser, server);
                checkPrint(browser, server);
                checkPdfViewer(browser, server);
                checkAudio(browser, server);
                checkMediaDevices(browser, server);
                checkContextMenu(browser, server);
                checkJsDialogs(host, browser, server);
                checkBrowserSettings(host, server);
                checkPageEvents(host, server);
                checkFrame(browser, server);
                checkMisc(browser, server);
                checkEngineOptions(host, server);
                checkDevToolsChannel(host, browser, server);
                checkEventsAndInjection(host, browser, server);
                checkProfilesPrintDevTools(host, browser, server);
                checkCasting(browser, server);
                reportCaptureLimit(browser, server);
            } finally {
                browser.close();
            }
        }

        System.out.println();
        if (failures.isEmpty()) {
            System.out.println("All checks passed");
            System.exit(0);
        }
        System.out.println("Failed " + failures.size() + " check(s):");
        failures.forEach(item -> System.out.println("  - " + item));
        System.exit(1);
    }

    // ---------------------------------------------------------------- 1. Zoom

    private static void checkZoom(Browser browser, ExtrasTestServer server) throws Exception {
        System.out.println("\n1. Zoom");

        List<Double> changes = new CopyOnWriteArrayList<>();
        java.util.function.Consumer<ZoomLevel> observer = level -> changes.add(level.value());
        browser.zoom().addObserver(observer);

        load(browser, server.url("/"));
        report("Initial zoom level is 100%", near(browser.zoom().levelAsync().get(5, TimeUnit.SECONDS).value(), 1.0));
        double baseWidth = number(browser, "window.innerWidth");

        browser.zoom().levelAsync(ZoomLevel.P_150).get(5, TimeUnit.SECONDS);
        Thread.sleep(200);
        report("Zoom level reads back as 150% after setting 150%",
                near(browser.zoom().levelAsync().get(5, TimeUnit.SECONDS).value(), 1.5));

        // Verify actual page scaling via devicePixelRatio and viewport CSS pixel width.
        // Element getBoundingClientRect() stays constant in CSS pixels because zoom scales the CSS pixel itself.
        report("Page scaled up: devicePixelRatio became 1.5",
                near(number(browser, "window.devicePixelRatio"), 1.5));
        double zoomedWidth = number(browser, "window.innerWidth");
        report("Viewport CSS width shrank by one third: " + baseWidth + " -> " + zoomedWidth,
                Math.abs(zoomedWidth - baseWidth / 1.5) <= 1);

        browser.zoom().inAsync().get(5, TimeUnit.SECONDS);
        report("Stepped zoom in to 175%",
                near(browser.zoom().levelAsync().get(5, TimeUnit.SECONDS).value(), 1.75));
        browser.zoom().outAsync().get(5, TimeUnit.SECONDS);
        report("Stepped zoom out back to 150%",
                near(browser.zoom().levelAsync().get(5, TimeUnit.SECONDS).value(), 1.5));

        load(browser, server.otherOriginBase() + "/other");
        report("Switching to another origin resets zoom level to 100%",
                near(browser.zoom().levelAsync().get(5, TimeUnit.SECONDS).value(), 1.0));
        load(browser, server.url("/"));
        report("Returning to original origin restores 150%",
                near(browser.zoom().levelAsync().get(5, TimeUnit.SECONDS).value(), 1.5));
        report("Page remains scaled after returning to original origin",
                near(number(browser, "window.devicePixelRatio"), 1.5));

        report("Received zoom level change notifications along the way", changes.size() >= 5);

        // Per-browser mode: zoom level persists across different origins
        browser.zoom().modeAsync(ZoomMode.PER_BROWSER).get(5, TimeUnit.SECONDS);
        browser.zoom().levelAsync(ZoomLevel.P_125).get(5, TimeUnit.SECONDS);
        load(browser, server.otherOriginBase() + "/other");
        report("In PER_BROWSER mode, zoom stays at 125% across origins",
                near(browser.zoom().levelAsync().get(5, TimeUnit.SECONDS).value(), 1.25));
        browser.zoom().modeAsync(ZoomMode.PER_ORIGIN).get(5, TimeUnit.SECONDS);

        // Disable zoom
        load(browser, server.url("/"));
        browser.zoom().levelAsync(ZoomLevel.P_200).get(5, TimeUnit.SECONDS);
        browser.zoom().disableAsync().get(5, TimeUnit.SECONDS);
        report("Disabling zoom resets level back to default",
                near(browser.zoom().levelAsync().get(5, TimeUnit.SECONDS).value(), 1.0));
        browser.zoom().levelAsync(ZoomLevel.P_200).get(5, TimeUnit.SECONDS);
        report("Setting zoom level while disabled has no effect",
                near(browser.zoom().levelAsync().get(5, TimeUnit.SECONDS).value(), 1.0));
        report("isEnabled() reports false", !browser.zoom().isEnabled());
        browser.zoom().enableAsync().get(5, TimeUnit.SECONDS);
        browser.zoom().levelAsync(ZoomLevel.P_200).get(5, TimeUnit.SECONDS);
        report("Re-enabling zoom allows setting level again",
                near(browser.zoom().levelAsync().get(5, TimeUnit.SECONDS).value(), 2.0));

        browser.zoom().resetAsync().get(5, TimeUnit.SECONDS);
        report("Resetting restores 100% zoom and devicePixelRatio",
                near(browser.zoom().levelAsync().get(5, TimeUnit.SECONDS).value(), 1.0)
                        && near(number(browser, "window.devicePixelRatio"), 1.0));
        browser.zoom().removeObserver(observer);
    }

    // ---------------------------------------------------------------- 2. Find in Page

    private static void checkFind(Browser browser, ExtrasTestServer server) throws Exception {
        System.out.println("\n2. Find in Page");
        load(browser, server.url("/find"));

        // Count actual occurrences directly from rendered body text rather than hardcoding.
        int expected = (int) number(browser,
                "(document.body.innerText.toLowerCase().match(/"
                + ExtrasTestServer.FIND_WORD + "/g) || []).length");
        System.out.println("  Counted " + expected + " occurrences in page body text");

        List<Integer> updates = new ArrayList<>();
        FindResult result = browser.textFinder()
                .find(ExtrasTestServer.FIND_WORD, FindOptions.defaults(),
                        r -> updates.add(r.numberOfMatches()))
                .get(20, TimeUnit.SECONDS);
        report("Match count agrees with page text count: " + result.numberOfMatches() + " vs " + expected,
                result.numberOfMatches() == expected);
        report("Landed on first match (0-based index)", result.selectedMatch() == 0);
        report("Selection bounding box is non-empty", result.selection().width() > 0 && result.selection().height() > 0);
        report("Final result has searching=false", !result.searching());
        report("Intermediate progress updates were delivered", updates.size() >= 1);

        FindResult next = browser.textFinder().find(ExtrasTestServer.FIND_WORD)
                .get(20, TimeUnit.SECONDS);
        report("Finding the same term again advances selection to index 1", next.selectedMatch() == 1);

        FindResult upper = browser.textFinder()
                .find(ExtrasTestServer.FIND_WORD_UPPER, new FindOptions(true, false))
                .get(20, TimeUnit.SECONDS);
        report("Case-sensitive search for uppercase token matches exactly 1 occurrence", upper.numberOfMatches() == 1);

        FindResult backward = browser.textFinder()
                .find(ExtrasTestServer.FIND_WORD, new FindOptions(false, true))
                .get(20, TimeUnit.SECONDS);
        report("Backward search reports the same total match count", backward.numberOfMatches() == expected);

        browser.textFinder().stopFindingAndClearSelection().get(5, TimeUnit.SECONDS);
        Thread.sleep(300);
        report("Page selection is cleared after stopFindingAndClearSelection()",
                String.valueOf(js(browser, "window.getSelection().toString()")).isEmpty());
    }

    // ---------------------------------------------------------------- 3. Fullscreen

    private static void checkFullScreen(Browser browser, ExtrasTestServer server) throws Exception {
        System.out.println("\n3. Fullscreen");
        load(browser, server.url("/fullscreen"));

        List<Boolean> events = new CopyOnWriteArrayList<>();
        java.util.function.Consumer<Boolean> observer = events::add;
        browser.fullScreen().addObserver(observer);

        report("Initially not in fullscreen", !browser.fullScreen().isFullScreen());
        click(browser, 100, 150);   // Button sits below the stage box
        Thread.sleep(1200);

        report("Received fullscreen enter event", !events.isEmpty() && events.get(0));
        report("isFullScreen() became true", browser.fullScreen().isFullScreen());
        report("Page document.fullscreenElement is populated",
                Boolean.TRUE.equals(js(browser, "!!document.fullscreenElement")));

        browser.fullScreen().exitAsync().get(5, TimeUnit.SECONDS);
        Thread.sleep(800);
        report("Received fullscreen exit event after exitAsync()",
                events.size() >= 2 && !events.get(events.size() - 1));
        report("isFullScreen() reverted to false after exiting", !browser.fullScreen().isFullScreen());
        report("Page document.fullscreenElement cleared",
                Boolean.FALSE.equals(js(browser, "!!document.fullscreenElement")));
        browser.fullScreen().removeObserver(observer);
    }

    // ---------------------------------------------------------------- 4. HTTP Cache

    private static void checkCache(Browser browser, ExtrasTestServer server) throws Exception {
        System.out.println("\n4. HTTP Cache");
        load(browser, server.url("/"));

        // /counter increments on each upstream hit and allows caching, so a cache hit returns
        // the same number whereas a re-fetch returns an incremented number.
        server.resetCounters();
        String first = fetchText(browser, server.url("/counter"));
        String second = fetchText(browser, server.url("/counter"));
        report("Second request hit HTTP cache and returned same counter: " + first + " / " + second,
                first.equals(second));
        report("Server received exactly 1 request", server.countOf("/counter") == 1);

        browser.httpCache().clear().get(20, TimeUnit.SECONDS);
        String third = fetchText(browser, server.url("/counter"));
        report("Request after clearing cache fetched fresh counter from origin: " + third, !third.equals(first));
        report("Server received a second request", server.countOf("/counter") == 2);
    }

    // ---------------------------------------------------------------- 5. Permissions

    private static void checkPermission(Browser browser, ExtrasTestServer server) throws Exception {
        System.out.println("\n5. Permissions");

        // Verify default behavior with no permission handler installed
        load(browser, server.url("/permission"));
        browser.permissions().setHandler(null).get(5, TimeUnit.SECONDS);
        click(browser, 100, 150);   // Request camera & microphone
        // Default engine denial typically arrives within 2s, but can take longer under heavy load; poll up to 10s
        String noHandler = "(no result)";
        for (int i = 0; i < 100 && noHandler.equals("(no result)"); i++) {
            Thread.sleep(100);
            noHandler = String.valueOf(js(browser, "window.__vlxMedia || '(no result)'"));
        }
        report("Media access is denied by default when no handler is installed: " + noHandler,
                noHandler.startsWith("denied"));

        // Install handler that grants all requests
        List<PermissionRequest> seen = new CopyOnWriteArrayList<>();
        browser.permissions().setHandler(request -> {
            seen.add(request);
            return PermissionResponse.grant();
        }).get(5, TimeUnit.SECONDS);

        load(browser, server.url("/permission"));
        click(browser, 100, 90);    // Request notifications
        Thread.sleep(2000);
        report("Notification permission request reached handler",
                seen.stream().anyMatch(r -> r.types().contains(PermissionType.NOTIFICATIONS)));
        report("Request carries matching origin",
                seen.stream().anyMatch(r -> r.origin().startsWith(server.base())));
        report("Notification request routed via permission prompt rather than media access",
                seen.stream().anyMatch(r -> r.types().contains(PermissionType.NOTIFICATIONS)
                        && !r.mediaAccess()));
        report("Page received 'granted'",
                "granted".equals(js(browser, "window.__vlxNotify")));

        click(browser, 100, 150);   // Request camera & microphone
        Thread.sleep(2500);
        report("Media access request reached handler with both audio and video types",
                seen.stream().anyMatch(r -> r.mediaAccess()
                        && r.types().contains(PermissionType.AUDIO_CAPTURE)
                        && r.types().contains(PermissionType.VIDEO_CAPTURE)));
        report("Page obtained media stream", "granted".equals(js(browser, "window.__vlxMedia")));

        // Switch handler to deny
        browser.permissions().setHandler(request -> PermissionResponse.deny())
                .get(5, TimeUnit.SECONDS);
        load(browser, server.url("/permission"));
        click(browser, 100, 150);
        Thread.sleep(2500);
        String denied = String.valueOf(js(browser, "window.__vlxMedia || '(no result)'"));
        report("Page received explicit denial when handler denies: " + denied, denied.startsWith("denied"));

        // Grant only a subset: page requests both audio and video, handler grants only audio.
        // CEF requires allowed_permissions to match required_permissions, so a partial grant
        // rejects the combined request rather than returning a partial stream.
        browser.permissions().setHandler(request -> {
            if (request.mediaAccess()) {
                return PermissionResponse.grant(Set.of(PermissionType.AUDIO_CAPTURE));
            }
            return PermissionResponse.grant();
        }).get(5, TimeUnit.SECONDS);
        load(browser, server.url("/permission"));
        click(browser, 100, 150);
        Thread.sleep(2500);
        String partial = String.valueOf(js(browser, "window.__vlxMedia || '(no result)'"));
        report("Combined audio+video request is denied when only audio is granted: " + partial,
                partial.startsWith("denied"));

        browser.permissions().setHandler(null).get(5, TimeUnit.SECONDS);
    }

    // ---------------------------------------------------------------- 6. Downloads

    private static void checkDownload(Browser browser, ExtrasTestServer server) throws Exception {
        System.out.println("\n6. Downloads");
        Path dir = Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-step4",
                "acceptance-downloads");
        deleteRecursively(dir);
        Files.createDirectories(dir);

        // No handler installed: engine cancels by default and writes no files to disk
        browser.downloads().setHandler(null).get(5, TimeUnit.SECONDS);
        load(browser, server.url("/downloadpage"));
        click(browser, 100, 20);
        Thread.sleep(2000);
        report("Download does not start when no handler is installed", browser.downloads().list().isEmpty());

        // Handler cancels download
        browser.downloads().setHandler(download -> DownloadDecision.cancel())
                .get(5, TimeUnit.SECONDS);
        load(browser, server.url("/downloadpage"));
        click(browser, 100, 20);
        Thread.sleep(2000);
        report("Canceled download writes no file to disk",
                !Files.exists(dir.resolve("small.bin")));
        report("Canceled download is excluded from list()", browser.downloads().list().isEmpty());

        // Normal download of a small file
        List<DownloadEvent> events = new CopyOnWriteArrayList<>();
        java.util.function.Consumer<DownloadEvent> observer = events::add;
        browser.downloads().addObserver(observer);
        browser.downloads().setHandler(download ->
                        DownloadDecision.saveTo(dir.resolve(download.target().suggestedFileName())))
                .get(5, TimeUnit.SECONDS);

        load(browser, server.url("/downloadpage"));
        click(browser, 100, 20);
        Path small = dir.resolve("small.bin");
        // Wait for the Finished event rather than file existence or state alone, because file
        // flush, Download state update, and observer notification occur in sequence.
        waitUntil(() -> events.stream().anyMatch(e -> e instanceof DownloadEvent.Finished),
                30000);

        List<Download> all = browser.downloads().list();
        report("Download recorded in list()", !all.isEmpty());
        Download done = all.get(all.size() - 1);
        report("Suggested filename matches", "small.bin".equals(done.target().suggestedFileName()));
        report("MIME type matches",
                "application/octet-stream".equals(done.target().mimeType().value()));
        report("Content-Disposition header preserved",
                done.target().contentDisposition().contains("small.bin"));
        report("Total byte length matches server response", done.target().totalBytes() == 65536);
        report("Received Updated progress event",
                events.stream().anyMatch(e -> e instanceof DownloadEvent.Updated));
        report("Received Finished event",
                events.stream().anyMatch(e -> e instanceof DownloadEvent.Finished));
        report("Download state is COMPLETE", done.state() == DownloadState.COMPLETE);
        report("File exists on disk with exact byte count: " + sizeOf(small), sizeOf(small) == 65536);
        report("fullPath() points to the saved file",
                done.fullPath() != null && done.fullPath().equals(small.toAbsolutePath()));
        report("File payload matches expected pattern (spot-checked 3 offsets)", contentLooksRight(small));

        // Slow download: pause and resume
        events.clear();
        load(browser, server.url("/downloadpage"));
        click(browser, 100, 80);
        Thread.sleep(1500);
        Download slow = lastDownload(browser);
        report("Slow download is IN_PROGRESS", slow.state() == DownloadState.IN_PROGRESS
                && slow.receivedBytes() > 0 && slow.receivedBytes() < slow.totalBytes());
        slow.pauseAsync().get(5, TimeUnit.SECONDS);
        Thread.sleep(600);
        long atPause = slow.receivedBytes();
        Thread.sleep(1200);
        report("isPaused() is true after pausing", slow.isPaused());
        report("Received byte count stops advancing while paused: " + atPause + " -> " + slow.receivedBytes(),
                slow.receivedBytes() == atPause);
        report("Received Paused event",
                events.stream().anyMatch(e -> e instanceof DownloadEvent.Paused));
        slow.resumeAsync().get(5, TimeUnit.SECONDS);
        Thread.sleep(1500);
        report("Received byte count advances again after resuming: " + slow.receivedBytes(),
                slow.receivedBytes() > atPause);
        report("Speed reading is non-negative", slow.currentSpeed() >= 0);
        report("Percent complete is within [0, 100]: " + slow.percentComplete(),
                slow.percentComplete() >= 0 && slow.percentComplete() <= 100);

        // Start another download to verify cancel
        events.clear();
        load(browser, server.url("/downloadpage"));
        click(browser, 100, 80);
        Thread.sleep(1200);
        Download toCancel = lastDownload(browser);
        toCancel.cancelAsync().get(5, TimeUnit.SECONDS);
        waitUntil(() -> events.stream().anyMatch(e -> e instanceof DownloadEvent.Canceled), 8000);
        report("Received Canceled event",
                events.stream().anyMatch(e -> e instanceof DownloadEvent.Canceled));
        report("Download state became CANCELLED after cancelAsync()", toCancel.state() == DownloadState.CANCELLED);

        browser.downloads().removeObserver(observer);
        browser.downloads().setHandler(null).get(5, TimeUnit.SECONDS);
    }

    // ---------------------------------------------------------------- 7. Print

    private static void checkPrint(Browser browser, ExtrasTestServer server) throws Exception {
        System.out.println("\n7. Print");
        Path dir = Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-step4",
                "acceptance-print");
        deleteRecursively(dir);
        Files.createDirectories(dir);
        load(browser, server.url("/print"));

        // Printable page contains three 240mm blocks; each fits on one A4 portrait page (3 pages total).
        Path a4 = dir.resolve("a4.pdf");
        browser.printers().pdfPrinter()
                .print(a4, PageLayout.defaults().withPaperSize(PaperSize.A4))
                .get(60, TimeUnit.SECONDS);
        report("Output is a valid PDF file", isPdf(a4));
        report("A4 portrait produces 3 pages: " + pageCount(a4), pageCount(a4) == 3);
        report("Paper size matches A4 portrait (MediaBox 595x842 pt)", mediaBoxIs(a4, 595.9, 841.9));

        Path landscape = dir.resolve("landscape.pdf");
        browser.printers().pdfPrinter()
                .print(landscape, PageLayout.defaults().withPaperSize(PaperSize.A4)
                        .withOrientation(Orientation.LANDSCAPE))
                .get(60, TimeUnit.SECONDS);
        report("Landscape swaps paper width and height (MediaBox 842x595 pt)",
                mediaBoxIs(landscape, 841.9, 595.9));
        report("240mm blocks overflow landscape height, doubling page count: " + pageCount(landscape),
                pageCount(landscape) == 6);

        Path onlySecond = dir.resolve("second.pdf");
        browser.printers().pdfPrinter()
                .print(onlySecond, PageLayout.defaults().withPaperSize(PaperSize.A4)
                        .withPageRanges("2"))
                .get(60, TimeUnit.SECONDS);
        report("Printing page range '2' outputs 1 page: " + pageCount(onlySecond),
                pageCount(onlySecond) == 1);

        // Verify margins take effect: 50mm margins leave only 197mm usable height, splitting each 240mm block across 2 pages
        Path wideMargins = dir.resolve("margins.pdf");
        browser.printers().pdfPrinter()
                .print(wideMargins, PageLayout.defaults().withPaperSize(PaperSize.A4)
                        .withMargins(PageMargins.ofMillimeters(50)))
                .get(60, TimeUnit.SECONDS);
        report("Widening margins to 50mm splits each block into 2 pages: " + pageCount(wideMargins),
                pageCount(wideMargins) == 6);

        Path noMargins = dir.resolve("nomargins.pdf");
        browser.printers().pdfPrinter()
                .print(noMargins, PageLayout.defaults().withPaperSize(PaperSize.A4)
                        .withMargins(PageMargins.none()))
                .get(60, TimeUnit.SECONDS);
        report("Zero margins return output to 3 pages: " + pageCount(noMargins), pageCount(noMargins) == 3);

        Path a5 = dir.resolve("a5.pdf");
        browser.printers().pdfPrinter()
                .print(a5, PageLayout.defaults().withPaperSize(PaperSize.A5))
                .get(60, TimeUnit.SECONDS);
        report("Switching to A5 updates paper dimensions (MediaBox 420x595 pt)", mediaBoxIs(a5, 419.5, 595.2));

        report("System printer list is non-empty", !browser.printers().list().isEmpty());
        report("Default printer is available", browser.printers().defaultPrinter().isPresent());
    }

    // ---------------------------------------------------------------- 8. Built-in PDF Viewer

    private static void checkPdfViewer(Browser browser, ExtrasTestServer server)
            throws Exception {
        System.out.println("\n8. Built-in PDF Viewer");
        Path dir = Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-step4",
                "acceptance-pdf");
        deleteRecursively(dir);
        Files.createDirectories(dir);
        browser.downloads().setHandler(download ->
                        DownloadDecision.saveTo(dir.resolve(download.target().suggestedFileName())))
                .get(5, TimeUnit.SECONDS);

        report("Enabled by default", browser.pdfViewer().isEnabled());

        // When enabled, navigating to a PDF renders inline instead of triggering a download
        int before = browser.downloads().list().size();
        load(browser, server.url("/pdf"));
        Thread.sleep(2000);
        report("PDF does not trigger download when viewer is enabled",
                browser.downloads().list().size() == before);

        browser.pdfViewer().disable().get(10, TimeUnit.SECONDS);
        report("isEnabled() returns false after disabling", !browser.pdfViewer().isEnabled());
        browser.navigate(server.url("/pdf")).get(5, TimeUnit.SECONDS);
        boolean downloaded = waitUntil(() -> browser.downloads().list().size() > before, 20000);
        report("PDF triggers download when viewer is disabled", downloaded);
        Path saved = dir.resolve("pdf.pdf");
        waitUntil(() -> Files.exists(saved), 10000);
        report("Downloaded file is a valid PDF: " + sizeOf(saved), isPdf(saved));

        browser.pdfViewer().enable().get(10, TimeUnit.SECONDS);
        report("isEnabled() returns true after re-enabling", browser.pdfViewer().isEnabled());
        browser.downloads().setHandler(null).get(5, TimeUnit.SECONDS);
    }

    // ---------------------------------------------------------------- 9. Audio

    private static void checkAudio(Browser browser, ExtrasTestServer server) throws Exception {
        System.out.println("\n9. Audio");
        List<AudioEvent> events = new CopyOnWriteArrayList<>();
        java.util.function.Consumer<AudioEvent> observer = events::add;
        browser.audio().addObserver(observer);

        report("Playback observation is off by default", !browser.audio().isObservingPlayback());
        browser.audio().observePlayback(true).get(5, TimeUnit.SECONDS);
        report("isObservingPlayback() is true after enabling", browser.audio().isObservingPlayback());

        load(browser, server.url("/media"));
        click(browser, 100, 30);
        boolean started = waitUntil(
                () -> events.stream().anyMatch(e -> e instanceof AudioEvent.StartedPlaying),
                15000);
        report("Received StartedPlaying event when audio began", started);
        report("isPlaying() became true", browser.audio().isPlaying());
        AudioEvent.StartedPlaying first = (AudioEvent.StartedPlaying) events.stream()
                .filter(e -> e instanceof AudioEvent.StartedPlaying).findFirst().orElseThrow();
        report("Event carries sample rate and channel count: " + first.sampleRate() + " Hz / "
                        + first.channels() + " ch",
                first.sampleRate() > 0 && first.channels() > 0);
        report("Page AudioContext state is running",
                "running".equals(js(browser, "window.__vlxAudioState")));

        browser.audio().mute().get(5, TimeUnit.SECONDS);
        report("isMuted() is true after mute()", browser.audio().isMuted());
        browser.audio().unmute().get(5, TimeUnit.SECONDS);
        report("isMuted() is false after unmute()", !browser.audio().isMuted());

        browser.audio().observePlayback(false).get(5, TimeUnit.SECONDS);
        report("isPlaying() resets to false when observation is disabled", !browser.audio().isPlaying());
        browser.audio().removeObserver(observer);
    }

    // ---------------------------------------------------------------- 10. Media Devices

    private static void checkMediaDevices(Browser browser, ExtrasTestServer server)
            throws Exception {
        System.out.println("\n10. Media Devices");

        // Switch to an origin that has never been granted media permission (Chromium scopes
        // permissions per origin; 127.0.0.1 was granted camera access earlier, localhost is clean).
        browser.permissions().setHandler(null).get(5, TimeUnit.SECONDS);
        load(browser, server.otherOriginBase() + "/permission");
        List<MediaDevice> before = browser.mediaDevices().list().get(20, TimeUnit.SECONDS);
        System.out.println("  Devices listed on unpermitted origin: " + before.size());
        report("Devices are still enumerable without permission (non-zero count)", !before.isEmpty());
        boolean namesHidden = before.stream().allMatch(d -> d.name().isEmpty());
        System.out.println("  Device labels hidden: " + namesHidden
                + " (first device label: '" + before.get(0).name() + "')");

        load(browser, server.url("/permission"));
        browser.permissions().setHandler(request -> PermissionResponse.grant())
                .get(5, TimeUnit.SECONDS);
        click(browser, 100, 150);
        Thread.sleep(2500);
        List<MediaDevice> after = browser.mediaDevices().list().get(20, TimeUnit.SECONDS);
        report("Device labels are populated after granting camera and microphone permission",
                after.stream().anyMatch(d -> !d.name().isEmpty()));
        report("Recognizes AUDIO_INPUT devices",
                after.stream().anyMatch(d -> d.type() == MediaDeviceType.AUDIO_INPUT));
        report("Recognizes VIDEO_INPUT devices",
                after.stream().anyMatch(d -> d.type() == MediaDeviceType.VIDEO_INPUT));

        List<MediaDevice> cameras =
                browser.mediaDevices().list(MediaDeviceType.VIDEO_INPUT).get(20, TimeUnit.SECONDS);
        report("Filtering by VIDEO_INPUT returns only cameras: " + cameras.size(),
                !cameras.isEmpty()
                        && cameras.stream().allMatch(d -> d.type() == MediaDeviceType.VIDEO_INPUT));
        browser.permissions().setHandler(null).get(5, TimeUnit.SECONDS);
    }

    // ------------------------------------------------------ 12. JavaScript Dialogs

    private static void checkJsDialogs(Path host, Browser browser, ExtrasTestServer server)
            throws Exception {
        System.out.println("\n12. JavaScript Dialogs");

        List<JsDialogRequest> seen = new CopyOnWriteArrayList<>();
        // Swap the response reference per sub-check while keeping a single handler installed.
        java.util.concurrent.atomic.AtomicReference<JsDialogResponse> answer =
                new java.util.concurrent.atomic.AtomicReference<>(JsDialogResponse.ok());
        browser.jsDialogs().setHandler(request -> {
            seen.add(request);
            return answer.get();
        }).get(5, TimeUnit.SECONDS);
        report("Dialog handler installed", browser.jsDialogs().handler() != null);

        load(browser, server.url("/dialog"));

        // alert: blocks execution on that statement until answered.
        seen.clear();
        js(browser, "window.runAlert('Watch out')");
        report("alert callback invoked", seen.size() == 1);
        JsDialogRequest alert = seen.isEmpty() ? null : seen.get(0);
        report("Dialog type is ALERT", alert != null && alert.type() == JsDialogType.ALERT);
        report("Alert message preserved: " + (alert == null ? "(none)" : alert.message()),
                alert != null && "Watch out".equals(alert.message()));
        report("Originating page URL preserved",
                alert != null && alert.url().startsWith(server.base()));
        report("Script execution resumed after alert response",
                "yes".equals(String.valueOf(js(browser, "document.getElementById('alertDone').textContent"))));

        // confirm: ok() returns true, cancel() returns false.
        seen.clear();
        answer.set(JsDialogResponse.ok());
        js(browser, "window.runConfirm('Are you sure?')");
        report("Dialog type is CONFIRM",
                seen.size() == 1 && seen.get(0).type() == JsDialogType.CONFIRM);
        report("Page receives true when answered with ok()", "true".equals(
                String.valueOf(js(browser, "document.getElementById('confirmResult').textContent"))));

        answer.set(JsDialogResponse.cancel());
        js(browser, "window.runConfirm('Are you sure?')");
        report("Page receives false when answered with cancel()", "false".equals(
                String.valueOf(js(browser, "document.getElementById('confirmResult').textContent"))));

        // prompt: ok(text) delivers the text to the page, cancel() delivers null.
        seen.clear();
        answer.set(JsDialogResponse.ok("Alice"));
        js(browser, "window.runPrompt('Your name', 'default-value')");
        JsDialogRequest prompt = seen.isEmpty() ? null : seen.get(0);
        report("Dialog type is PROMPT",
                prompt != null && prompt.type() == JsDialogType.PROMPT);
        report("Default prompt text preserved: " + (prompt == null ? "(none)" : prompt.defaultText()),
                prompt != null && "default-value".equals(prompt.defaultText()));
        report("Page receives entered text when answered with ok(text)", "Alice".equals(
                String.valueOf(js(browser, "document.getElementById('promptResult').textContent"))));

        answer.set(JsDialogResponse.cancel());
        js(browser, "window.runPrompt('Your name', 'default-value')");
        report("Page receives null when answered with cancel()", "null".equals(
                String.valueOf(js(browser, "document.getElementById('promptResult').textContent"))));

        checkBeforeUnload(browser, server, seen, answer);
        checkNoDialogHandler(host, server);
    }

    /**
     * beforeunload: answering stay() blocks navigation; answering leave() proceeds.
     *
     * <p>Click the page before navigating: Chromium requires prior user activation before firing
     * {@code beforeunload}, otherwise navigation proceeds silently without invoking the callback.
     */
    private static void checkBeforeUnload(Browser browser, ExtrasTestServer server,
                                          List<JsDialogRequest> seen,
                                          java.util.concurrent.atomic.AtomicReference<JsDialogResponse> answer)
            throws Exception {
        load(browser, server.url("/unload"));
        click(browser, 40, 20);
        Thread.sleep(150);

        seen.clear();
        answer.set(JsDialogResponse.stay());
        browser.navigate(server.url("/")).get(5, TimeUnit.SECONDS);
        Thread.sleep(1500);
        JsDialogRequest unload = seen.isEmpty() ? null : seen.get(0);
        report("beforeunload callback invoked", unload != null);
        report("Dialog type is BEFORE_UNLOAD",
                unload != null && unload.type() == JsDialogType.BEFORE_UNLOAD);
        report("Browser remained on /unload after answering stay()", browser.url().endsWith("/unload"));

        seen.clear();
        answer.set(JsDialogResponse.leave());
        load(browser, server.url("/"));
        report("Navigation completed after answering leave()", browser.url().endsWith(server.base() + "/")
                || browser.url().equals(server.url("/")));
    }

    /**
     * Behavior when no dialog handler is installed: {@code alert} must not freeze the renderer,
     * {@code confirm} returns {@code false}, {@code prompt} returns {@code null}, and pages with
     * {@code beforeunload} listeners can still navigate away normally.
     *
     * <p>Verified in a dedicated browser instance so any hang is isolated: delegating unhandled
     * dialogs to CEF's default handler in off-screen mode would otherwise block waiting for an
     * unrendered native dialog.
     */
    private static void checkNoDialogHandler(Path host, ExtrasTestServer server) throws Exception {
        Browser plain = launch(host, server.url("/dialog"));
        try {
            js(plain, "window.runAlert('Unhandled alert')");
            report("alert does not freeze page when no handler is installed", "yes".equals(String.valueOf(
                    js(plain, "document.getElementById('alertDone').textContent"))));
            js(plain, "window.runConfirm('Unhandled confirm')");
            report("confirm returns false when no handler is installed", "false".equals(String.valueOf(
                    js(plain, "document.getElementById('confirmResult').textContent"))));
            js(plain, "window.runPrompt('Unhandled prompt', 'default-value')");
            report("prompt returns null when no handler is installed", "null".equals(String.valueOf(
                    js(plain, "document.getElementById('promptResult').textContent"))));

            load(plain, server.url("/unload"));
            click(plain, 40, 20);
            Thread.sleep(150);
            load(plain, server.url("/"));
            report("Page with beforeunload navigates normally when no handler is installed",
                    !plain.url().endsWith("/unload"));
        } catch (java.util.concurrent.TimeoutException e) {
            report("Unhandled dialogs do not freeze page (timed out)", false);
        } finally {
            plain.close();
        }
    }

    // ---------------------------------------------------------------- 11. Context Menu Item Model

    private static void checkContextMenu(Browser browser, ExtrasTestServer server)
            throws Exception {
        System.out.println("\n11. Context Menu Item Model");
        load(browser, server.url("/menu"));

        List<ContextMenu> menus = new CopyOnWriteArrayList<>();
        report("Menu item model is not provided by default", !browser.contextMenu().isModelProvided());

        // Confirm no menu model arrives while provideModel is false
        browser.contextMenu().setHandler(menu -> {
            menus.add(menu);
            return MenuChoice.cancel();
        }).get(5, TimeUnit.SECONDS);
        rightClick(browser, 100, 40);
        Thread.sleep(1200);
        report("No menu model delivered while disabled", menus.isEmpty());

        browser.contextMenu().provideModel(true).get(5, TimeUnit.SECONDS);
        rightClick(browser, 100, 40);
        boolean gotPlain = waitUntil(() -> !menus.isEmpty(), 8000);
        report("Received menu model when right-clicking plain text after enabling", gotPlain);
        List<ContextMenuItem> plain = gotPlain ? menus.get(0).items() : List.of();
        System.out.println("  Menu items on plain text: "
                + plain.stream().map(ContextMenuItem::text).toList());
        report("Menu items list is non-empty", !plain.isEmpty());
        report("Mnemonic ampersands (&) are stripped from text()",
                plain.stream().noneMatch(item -> item.text().contains("&")));
        report("Raw text preserves mnemonic ampersands (e.g. &Copy)",
                plain.stream().anyMatch(item -> item.rawText().contains("&")));

        menus.clear();
        rightClick(browser, 100, 130);   // On input field
        boolean gotEditable = waitUntil(() -> !menus.isEmpty(), 8000);
        List<ContextMenuItem> editable = gotEditable ? menus.get(0).items() : List.of();
        System.out.println("  Menu items on input field: "
                + editable.stream().map(ContextMenuItem::text).toList());
        report("Right-clicking an input field produces different menu items than plain text",
                editable.size() != plain.size());
        report("Input field menu includes Paste command",
                editable.stream().anyMatch(item -> item.commandId() == MenuCommands.PASTE));
        report("Menu includes a separator item", editable.stream().anyMatch(ContextMenuItem::isSeparator));

        // Execute a menu command: pick 'Select All' on the input field and verify selection in DOM
        menus.clear();
        java.util.concurrent.CompletableFuture<Void> picked =
                new java.util.concurrent.CompletableFuture<>();
        browser.contextMenu().setAsyncHandler((menu, reply) -> {
            menus.add(menu);
            ContextMenuItem selectAll = menu.items().stream()
                    .filter(item -> item.commandId() == MenuCommands.SELECT_ALL)
                    .findFirst().orElse(null);
            reply.accept(selectAll == null ? MenuChoice.cancel()
                    : MenuChoice.select(selectAll.commandId()));
            picked.complete(null);
        }).get(5, TimeUnit.SECONDS);
        click(browser, 100, 130);
        rightClick(browser, 100, 130);
        picked.get(10, TimeUnit.SECONDS);
        Thread.sleep(800);
        String expectedFieldValue = String.valueOf(js(browser, "document.getElementById('field').value"));
        String selected = String.valueOf(js(browser,
                "const f = document.getElementById('field');"
                + " f.value.substring(f.selectionStart, f.selectionEnd)"));
        report("Picking 'Select All' from menu selects the entire input value: '" + selected + "'",
                !expectedFieldValue.isEmpty() && expectedFieldValue.equals(selected));

        browser.contextMenu().provideModel(false).get(5, TimeUnit.SECONDS);
        browser.contextMenu().setHandler(null).get(5, TimeUnit.SECONDS);
    }

    // ------------------------------------------------------ 13. Per-Instance BrowserSettings

    /**
     * BrowserSettings: each setting is verified in its own dedicated browser instance because
     * these options take effect at instance creation time.
     *
     * <p>Assertions verify observable side effects rather than trusting configuration getters:
     * JavaScript toggle is checked via document title mutation, image loading via HTTP request
     * count for {@code /pixel.png}, standard font via computed style, and background colors by
     * sampling pixels directly from the shared-memory frame buffer.
     */
    private static void checkBrowserSettings(Path host, ExtrasTestServer server) throws Exception {
        System.out.println("\n13. Per-Instance BrowserSettings");

        String settingsHtml = fetchRawHtml(server, "/settings");
        String expectedNoJsTitle = extractPattern(settingsHtml, "<title>([^<]+)</title>");
        String expectedJsTitle = extractJsStringArg(settingsHtml, "document\\.title\\s*=\\s*");

        // 1. Default settings preserve normal behavior: scripts execute and images load.
        int before = server.countOf("/pixel.png");
        Browser plain = launchWith(host, server.url("/settings"), BrowserSettings.defaults());
        try {
            report("Scripts execute under default settings (title updated by script)",
                    expectedJsTitle.equals(plain.title()));
            report("Images load under default settings", server.countOf("/pixel.png") == before + 1);
            report("settings() returns the BrowserSettings used at launch",
                    plain.settings().equals(BrowserSettings.defaults()));
        } finally {
            plain.close();
        }

        // 2. Disable JavaScript: title remains the static HTML <title>.
        Browser noJs = launchWith(host, server.url("/settings"),
                BrowserSettings.builder().javaScriptEnabled(false).build());
        try {
            report("Scripts do not execute when JavaScript is disabled",
                    expectedNoJsTitle.equals(noJs.title()));
        } finally {
            noJs.close();
        }

        // 3. Disable images: server receives no request for the image resource.
        before = server.countOf("/pixel.png");
        Browser noImages = launchWith(host, server.url("/settings"),
                BrowserSettings.builder().imagesEnabled(false).build());
        try {
            Thread.sleep(500);
            report("Server receives no image requests when images are disabled",
                    server.countOf("/pixel.png") == before);
            report("Disabling images does not disable scripts",
                    expectedJsTitle.equals(noImages.title()));
        } finally {
            noImages.close();
        }

        // 4. Override standard font family.
        Browser mono = launchWith(host, server.url("/settings"),
                BrowserSettings.builder().standardFont("Courier New").build());
        try {
            report("Computed body fontFamily uses Courier New when configured as standardFont",
                    String.valueOf(js(mono, "getComputedStyle(document.body).fontFamily"))
                            .contains("Courier New"));
        } finally {
            mono.close();
        }

        // 5. Disable localStorage and WebGL.
        Browser locked = launchWith(host, server.url("/settings"), BrowserSettings.builder()
                .localStorageEnabled(false)
                .webGlEnabled(false)
                .build());
        try {
            report("localStorage access throws when disabled", "blocked".equals(String.valueOf(js(locked,
                    "(function(){try{localStorage.setItem('a','b');return 'ok';}"
                            + "catch(e){return 'blocked';}})()"))));
            report("WebGL context creation returns null when disabled", Boolean.TRUE.equals(js(locked,
                    "document.createElement('canvas').getContext('webgl') === null")));
        } finally {
            locked.close();
        }

        // 6. Opaque background color and transparent background, sampled directly from shared memory.
        Browser colored = launchWith(host, server.url("/blank"),
                BrowserSettings.builder().backgroundColor(0xFF102030).build());
        try {
            int pixel = samplePixel(colored);
            report("Background color #102030 appears in rendered frame (actual "
                            + String.format("#%06X", pixel & 0xFFFFFF) + ")",
                    (pixel & 0xFFFFFF) == 0x102030);
        } finally {
            colored.close();
        }
        Browser transparent = launchWith(host, server.url("/blank"),
                BrowserSettings.builder().transparentBackground().build());
        try {
            int pixel = samplePixel(transparent);
            report("Transparent background produces alpha=0 in rendered frame (actual "
                            + ((pixel >>> 24) & 0xFF) + ")", ((pixel >>> 24) & 0xFF) == 0);
            report("isTransparentBackground() returns true",
                    transparent.settings().isTransparentBackground());
        } finally {
            transparent.close();
        }
    }

    /** Samples pixel (10, 10) from the rendered frame buffer, avoiding edges. */
    private static int samplePixel(Browser browser) throws Exception {
        FrameBuffer frames = browser.frameBuffer();
        int[] pixels = new int[frames.width() * frames.height()];
        for (int attempt = 0; attempt < 100; attempt++) {
            if (frames.poll(pixels)) {
                return pixels[10 * frames.width() + 10];
            }
            Thread.sleep(50);
        }
        throw new IllegalStateException("Timed out waiting for a rendered frame");
    }

    private static Browser launchWith(Path host, String url, BrowserSettings settings)
            throws Exception {
        CompletableFuture<Void> loaded = new CompletableFuture<>();
        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(host)
                .url(url)
                .size(1024, 768)
                .settings(settings)
                .inheritHostOutput(Boolean.getBoolean("vlxwebview.hostLog"))
                .listener(event -> {
                    if (event instanceof BrowserEvent.LoadFinished) {
                        loaded.complete(null);
                    }
                })
                .build());
        loaded.get(30, TimeUnit.SECONDS);
        Thread.sleep(400);
        return browser;
    }

    // ------------------------------------------------------------ 14. Page Events

    /**
     * Console messages, status bar text, load progress, frame lifecycle, focus, and render process state.
     *
     * <p>These events are pushed proactively by the engine, so a dedicated instance is launched
     * with its listener attached prior to initial navigation to avoid missing early events.
     */
    private static void checkPageEvents(Path host, ExtrasTestServer server) throws Exception {
        System.out.println("\n14. Page Events");

        String eventsHtml = fetchRawHtml(server, "/events");
        String expectedWarn = extractJsStringArg(eventsHtml, "console\\.warn\\(\\s*");
        String expectedError = extractJsStringArg(eventsHtml, "console\\.error\\(\\s*");

        List<BrowserEvent> seen = new CopyOnWriteArrayList<>();
        CompletableFuture<Void> loaded = new CompletableFuture<>();
        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(host)
                .url(server.url("/events"))
                .size(800, 600)
                .inheritHostOutput(Boolean.getBoolean("vlxwebview.hostLog"))
                .listener(event -> {
                    seen.add(event);
                    if (event instanceof BrowserEvent.LoadFinished finished
                            && finished.url().endsWith("/events")) {
                        loaded.complete(null);
                    }
                })
                .build());
        try {
            loaded.get(30, TimeUnit.SECONDS);
            Thread.sleep(800);

            // 1. Console messages.
            List<BrowserEvent.ConsoleMessageReceived> console = seen.stream()
                    .filter(e -> e instanceof BrowserEvent.ConsoleMessageReceived)
                    .map(e -> (BrowserEvent.ConsoleMessageReceived) e).toList();
            report("Received console.log, warn, and error messages", console.size() >= 3);
            report("Console message text matches", console.stream()
                    .anyMatch(m -> expectedWarn.equals(m.message())));
            report("Console levels distinguish WARNING and ERROR",
                    console.stream().anyMatch(m -> expectedWarn.equals(m.message())
                            && m.level() == BrowserEvent.ConsoleLevel.WARNING)
                            && console.stream().anyMatch(m -> expectedError.equals(m.message())
                            && m.level() == BrowserEvent.ConsoleLevel.ERROR));
            report("Console event includes script source URL and line number", console.stream()
                    .anyMatch(m -> m.source().endsWith("/events") && m.line() > 0));

            // 2. Load progress.
            List<Double> progress = seen.stream()
                    .filter(e -> e instanceof BrowserEvent.LoadProgressChanged)
                    .map(e -> ((BrowserEvent.LoadProgressChanged) e).progress()).toList();
            report("Load progress events emitted: " + progress, !progress.isEmpty());
            report("Final load progress reaches 1.0",
                    !progress.isEmpty() && progress.get(progress.size() - 1) == 1.0);

            // 3. Frame events: the embedded iframe emits non-main-frame creation events.
            List<BrowserEvent.FrameChanged> frames = seen.stream()
                    .filter(e -> e instanceof BrowserEvent.FrameChanged)
                    .map(e -> (BrowserEvent.FrameChanged) e).toList();
            report("Frame CREATED event emitted for child iframe", frames.stream()
                    .anyMatch(f -> f.change() == BrowserEvent.FrameChange.CREATED
                            && !f.mainFrame()));
            report("Child frame event carries parent frame ID", frames.stream()
                    .anyMatch(f -> !f.mainFrame() && !f.parentId().isEmpty()));

            // 4. Render process startup.
            report("RenderProcessState.STARTED event emitted", seen.stream()
                    .anyMatch(e -> e instanceof BrowserEvent.RenderProcessChanged r
                            && r.state() == BrowserEvent.RenderProcessState.STARTED));

            // 5. Focus: granting focus in off-screen mode causes the engine to confirm FocusChange.GAINED.
            seen.clear();
            browser.setFocus(true).get(5, TimeUnit.SECONDS);
            Thread.sleep(500);
            report("Engine emits FocusChange.GAINED after setFocus(true)", seen.stream()
                    .anyMatch(e -> e instanceof BrowserEvent.FocusChanged f
                            && f.change() == BrowserEvent.FocusChange.GAINED));

            // 6. Status bar text when hovering over a link.
            seen.clear();
            browser.sendMouseMove(20, 20, 0).get(5, TimeUnit.SECONDS);
            Thread.sleep(700);
            report("Hovering over link emits StatusChanged with target URL", seen.stream()
                    .anyMatch(e -> e instanceof BrowserEvent.StatusChanged s
                            && s.statusText().endsWith("/other")));
        } finally {
            browser.close();
        }

        checkRenderProcessCrash(host, server);
    }

    /**
     * Render process crash isolation: renderer terminates, while the native host and JVM stay alive.
     *
     * <p>Triggers a deliberate renderer crash via Chromium's built-in {@code chrome://crash} URL
     * inside an isolated browser instance.
     */
    private static void checkRenderProcessCrash(Path host, ExtrasTestServer server)
            throws Exception {
        String expectedJsTitle = extractJsStringArg(
                fetchRawHtml(server, "/settings"), "document\\.title\\s*=\\s*");
        List<BrowserEvent> seen = new CopyOnWriteArrayList<>();
        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(host)
                .url(server.url("/blank"))
                .size(400, 300)
                .inheritHostOutput(Boolean.getBoolean("vlxwebview.hostLog"))
                .listener(seen::add)
                .build());
        try {
            Thread.sleep(1200);
            seen.clear();
            // Navigation to chrome://crash terminates the renderer immediately rather than finishing load.
            browser.navigate("chrome://crash").exceptionally(e -> null);
            for (int i = 0; i < 60 && seen.stream().noneMatch(
                    e -> e instanceof BrowserEvent.RenderProcessChanged r
                            && r.state() == BrowserEvent.RenderProcessState.TERMINATED); i++) {
                Thread.sleep(100);
            }
            BrowserEvent.RenderProcessChanged crash = seen.stream()
                    .filter(e -> e instanceof BrowserEvent.RenderProcessChanged)
                    .map(e -> (BrowserEvent.RenderProcessChanged) e)
                    .filter(r -> r.state() == BrowserEvent.RenderProcessState.TERMINATED)
                    .findFirst().orElse(null);
            report("RenderProcessState.TERMINATED event emitted on renderer crash", crash != null);
            report("Crash event carries non-NORMAL termination status: "
                            + (crash == null ? "(none)" : crash.status()),
                    crash != null && crash.status() != BrowserEvent.TerminationStatus.NORMAL);
            report("Host process remains alive after renderer crash", browser.isAlive());
            // Browser remains usable after crash: navigating again spawns a fresh renderer and loads normally.
            load(browser, server.url("/settings"));
            report("Subsequent navigation recovers and loads page after renderer crash",
                    expectedJsTitle.equals(browser.title()));
        } finally {
            browser.close();
        }
    }

    // -------------------------------------------------------- 15. Frame Content Operations

    /** HTML source, plain text, URL, text selection, localStorage, and sessionStorage on Frame. */
    private static void checkFrame(Browser browser, ExtrasTestServer server) throws Exception {
        System.out.println("\n15. Frame Content Operations");

        String expectedLinkText = extractPattern(fetchRawHtml(server, "/events"),
                "<a\\b[^>]*\\bid=\"link\"[^>]*>([^<]+)</a>");

        load(browser, server.url("/events"));
        Frame frame = browser.mainFrame().orElseThrow();

        report("Frame is main frame", frame.isMain());
        report("Frame URL matches", frame.urlAsync().get(5, TimeUnit.SECONDS).endsWith("/events"));

        String html = frame.htmlAsync().get(10, TimeUnit.SECONDS);
        report("Retrieved HTML source (" + html.length() + " chars)",
                html.contains("<iframe") && html.contains("id=\"link\""));
        String text = frame.textAsync().get(10, TimeUnit.SECONDS);
        report("Retrieved plain text containing link text: " + text.replace("\n", " ").trim(),
                !expectedLinkText.isEmpty() && text.contains(expectedLinkText));
        report("Plain text strips HTML tags", !text.contains("<iframe"));

        // Selection: select the link element via JS and read selection back from Java.
        js(browser, "(function(){var r=document.createRange();"
                + "r.selectNodeContents(document.getElementById('link'));"
                + "var s=window.getSelection();s.removeAllRanges();s.addRange(r);})()");
        Thread.sleep(200);
        report("hasSelectionAsync() returns true", frame.hasSelectionAsync().get(5, TimeUnit.SECONDS));
        report("selectionAsTextAsync() matches selected link text",
                expectedLinkText.equals(frame.selectionAsTextAsync().get(5, TimeUnit.SECONDS)));
        report("selectionAsHtmlAsync() contains selected link text",
                frame.selectionAsHtmlAsync().get(5, TimeUnit.SECONDS).contains(expectedLinkText));
        js(browser, "window.getSelection().removeAllRanges()");
        Thread.sleep(200);
        report("hasSelectionAsync() returns false after clearing selection",
                !frame.hasSelectionAsync().get(5, TimeUnit.SECONDS));

        // localStorage: put, get, contains, length, key(index), remove, clear.
        WebStorage storage = frame.localStorage();
        storage.clearAsync().get(5, TimeUnit.SECONDS);
        storage.putItemAsync("token", "abc\"def").get(5, TimeUnit.SECONDS);
        report("localStorage stores and reads back values containing quotes",
                "abc\"def".equals(storage.itemAsync("token").get(5, TimeUnit.SECONDS).orElse(null)));
        report("containsAsync() reports presence accurately",
                storage.containsAsync("token").get(5, TimeUnit.SECONDS)
                        && !storage.containsAsync("nope").get(5, TimeUnit.SECONDS));
        report("lengthAsync() is 1", storage.lengthAsync().get(5, TimeUnit.SECONDS) == 1);
        report("keyAsync(0) returns stored key",
                "token".equals(storage.keyAsync(0).get(5, TimeUnit.SECONDS).orElse(null)));
        report("Missing key returns Optional.empty()",
                storage.itemAsync("nope").get(5, TimeUnit.SECONDS).isEmpty());
        storage.removeItemAsync("token").get(5, TimeUnit.SECONDS);
        report("Item is gone after removeItemAsync()",
                storage.lengthAsync().get(5, TimeUnit.SECONDS) == 0);

        // sessionStorage is isolated from localStorage.
        frame.sessionStorage().putItemAsync("k", "v").get(5, TimeUnit.SECONDS);
        report("sessionStorage is independent from localStorage",
                frame.sessionStorage().itemAsync("k").get(5, TimeUnit.SECONDS).isPresent()
                        && storage.itemAsync("k").get(5, TimeUnit.SECONDS).isEmpty());
        frame.sessionStorage().clearAsync().get(5, TimeUnit.SECONDS);
    }

    // ------------------------------------------------------------ 16. Miscellaneous

    /** Version info, favicons, navigation history entries, URL download, and HTTP auth cache clear. */
    private static void checkMisc(Browser browser, ExtrasTestServer server) throws Exception {
        System.out.println("\n16. Miscellaneous");

        var version = browser.versionInfo().get(5, TimeUnit.SECONDS);
        report("CEF version readable: " + version.cef(), version.cef().contains("chromium-"));
        report("Chromium version readable: " + version.chromium(),
                version.chromium().matches("\\d+\\.\\d+\\.\\d+\\.\\d+"));

        // Navigation history: visit 3 pages; history must list at least 3 entries with the last marked current.
        load(browser, server.url("/"));
        load(browser, server.url("/other"));
        load(browser, server.url("/settings"));
        var entries = browser.navigationEntries().get(5, TimeUnit.SECONDS);
        report("Navigation history listed (" + entries.size() + " entries)", entries.size() >= 3);
        report("Last entry is marked current", !entries.isEmpty()
                && entries.get(entries.size() - 1).current()
                && entries.get(entries.size() - 1).url().endsWith("/settings"));
        report("History entries include page titles", entries.stream().anyMatch(e -> !e.title().isEmpty()));

        // Favicon: first verify an icon-less page returns an empty image without throwing,
        // then load a page declaring an icon and verify the image bytes are downloaded.
        var noIcon = browser.faviconAsync().get(10, TimeUnit.SECONDS);
        report("faviconAsync() returns empty image without throwing on page without icon",
                noIcon.width() == 0 && noIcon.height() == 0);

        List<BrowserEvent> iconEvents = new CopyOnWriteArrayList<>();
        java.util.function.Consumer<BrowserEvent> iconWatch = iconEvents::add;
        browser.addListener(iconWatch);
        load(browser, server.url("/favicon"));
        Thread.sleep(500);
        report("FaviconChanged event emitted with declared icon URL", iconEvents.stream()
                .anyMatch(e -> e instanceof BrowserEvent.FaviconChanged f
                        && f.iconUrls().stream().anyMatch(u -> u.endsWith("/pixel.png"))));
        browser.removeListener(iconWatch);
        var icon = browser.faviconAsync().get(15, TimeUnit.SECONDS);
        report("Favicon image downloaded: " + icon.width() + "x" + icon.height()
                + ", " + icon.pixels().length + " bytes",
                icon.width() > 0 && icon.height() > 0
                        && icon.pixels().length == icon.width() * icon.height() * 4);

        // Programmatic download by URL.
        Path target = workDir("vlx-download").resolve("byurl.bin");
        CompletableFuture<Void> finished = new CompletableFuture<>();
        browser.downloads().setHandler(download -> DownloadDecision.saveTo(target))
                .get(5, TimeUnit.SECONDS);
        java.util.function.Consumer<DownloadEvent> observer = event -> {
            if (event instanceof DownloadEvent.Finished) {
                finished.complete(null);
            }
        };
        browser.downloads().addObserver(observer);
        browser.downloadUrlAsync(server.url("/download/byurl.bin")).get(5, TimeUnit.SECONDS);
        try {
            finished.get(20, TimeUnit.SECONDS);
            report("downloadUrlAsync() saved file to disk: " + Files.size(target) + " bytes",
                    Files.exists(target) && Files.size(target) > 0);
        } catch (java.util.concurrent.TimeoutException e) {
            report("downloadUrlAsync() saved file to disk (timed out)", false);
        } finally {
            browser.downloads().removeObserver(observer);
            Files.deleteIfExists(target);
        }

        // Clear HTTP authentication credentials cache (end-to-end re-challenge is verified in NetAcceptance).
        browser.httpAuthCache().clearAsync().get(5, TimeUnit.SECONDS);
        report("httpAuthCache().clearAsync() completes without error", true);
    }

    // ---------------------------------------------------- 17. Engine Startup Options

    /** User-Agent, Accept-Language, UI locale, incognito mode, and extra command-line switches. */
    private static void checkEngineOptions(Path host, ExtrasTestServer server) throws Exception {
        System.out.println("\n17. Engine Startup Options");

        Browser custom = launchWithEngine(host, server.url("/echo"), EngineOptions.builder()
                .userAgent("VlxWebViewTest/1.0")
                .acceptLanguages("de-DE,de;q=0.9")
                .language("de")
                .build());
        try {
            report("Custom User-Agent sent in HTTP request header",
                    "VlxWebViewTest/1.0".equals(String.valueOf(
                            js(custom, "document.getElementById('ua').textContent"))));
            report("navigator.userAgent matches custom User-Agent",
                    "VlxWebViewTest/1.0".equals(String.valueOf(js(custom, "navigator.userAgent"))));
            report("Custom Accept-Language sent in HTTP request header: " + js(custom,
                    "document.getElementById('al').textContent"),
                    String.valueOf(js(custom, "document.getElementById('al').textContent"))
                            .startsWith("de-DE"));
            report("UI locale applied to navigator.language: "
                            + js(custom, "navigator.language"),
                    String.valueOf(js(custom, "navigator.language")).startsWith("de"));
        } finally {
            custom.close();
        }

        // Incognito mode: profile data is kept in memory only and never persisted to disk.
        // Place runtime directory under ~/Temp so Unix domain socket paths stay within the 104-byte limit.
        Path runtime = workDir("vlx-incognito");
        Browser incognito = Browser.launch(BrowserOptions.builder()
                .hostExecutable(host)
                .url(server.url("/blank"))
                .size(400, 300)
                .runtimeDirectory(runtime)
                .engine(EngineOptions.builder().incognito(true).build())
                .inheritHostOutput(Boolean.getBoolean("vlxwebview.hostLog"))
                .build());
        try {
            Thread.sleep(1500);
            // Global engine state still lives under instanceDirectory (avoiding fallback to shared OS paths);
            // verify that profile cookies are never written to disk.
            js(incognito, "document.cookie = 'incog=1; path=/; max-age=3600'; true");
            incognito.network().cookies().flush().get(5, TimeUnit.SECONDS);
            report("Page loads normally in incognito mode",
                    Boolean.TRUE.equals(js(incognito, "document.readyState === 'complete'")));
            // Scan all files in instanceDirectory to ensure the cookie value never landed on disk
            List<String> unreadable = new ArrayList<>();
            boolean cookieOnDisk = scanFor(incognito.instanceDirectory(), "incog=1", unreadable);
            if (!unreadable.isEmpty()) {
                // On Windows, the running host holds exclusive locks on SQLite/LevelDB files.
                // Since cookies were already flushed above, terminate the host to release locks and rescan.
                System.out.println("  " + unreadable.size() + " file(s) locked while host is running; rescanning after host exit");
                ProcessHandle.of(incognito.hostProcessId()).ifPresent(ProcessHandle::destroyForcibly);
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                do {
                    Thread.sleep(500);
                    unreadable.clear();
                    cookieOnDisk = scanFor(incognito.instanceDirectory(), "incog=1", unreadable);
                } while (!unreadable.isEmpty() && System.nanoTime() < deadline);
            }
            // Any remaining unreadable file prevents confirming absence from disk and fails the check
            report("Cookies set in incognito mode are not written to disk"
                            + (unreadable.isEmpty() ? "" : " (unreadable: " + unreadable + ")"),
                    !cookieOnDisk && unreadable.isEmpty());
        } finally {
            incognito.close();
        }

        // Extra command-line switches.
        Browser switched = launchWithEngine(host, server.url("/blank"), EngineOptions.builder()
                .addSwitch("js-flags=--harmony")
                .userAgent("VlxSwitchTest/1.0")
                .build());
        try {
            report("Instance launches normally with custom command-line switches",
                    "VlxSwitchTest/1.0".equals(String.valueOf(js(switched, "navigator.userAgent"))));
        } finally {
            switched.close();
        }
    }

    private static void checkDevToolsChannel(Path host, Browser browser, ExtrasTestServer server)
            throws Exception {
        System.out.println("\n19. DevTools Channel and Runtime Settings");

        String version = browser.devToolsCall("Browser.getVersion", "{}").get(10, TimeUnit.SECONDS);
        report("Direct DevTools call Browser.getVersion: " + abbreviateText(version),
                version.contains("\"product\""));

        // Runtime User-Agent override: both HTTP header and navigator.userAgent must update
        browser.userAgentAsync("VlxRuntime/2.0").get(10, TimeUnit.SECONDS);
        load(browser, server.url("/echo"));
        report("Runtime User-Agent override reached server: " + js(browser, "document.getElementById('ua').textContent"),
                "VlxRuntime/2.0".equals(String.valueOf(js(browser, "document.getElementById('ua').textContent"))));
        report("Browser.userAgentAsync() reads back runtime User-Agent",
                "VlxRuntime/2.0".equals(browser.userAgentAsync().get(10, TimeUnit.SECONDS)));
        browser.userAgentDataAsync(io.vlinx.webview.net.UserAgentData.newBuilder()
                .addBrand(io.vlinx.webview.net.UserAgentBrand.create("VlxBrand", "9"))
                .platform("macOS").build()).get(10, TimeUnit.SECONDS);
        load(browser, server.url("/blank"));
        Object brands = js(browser, "navigator.userAgentData ? navigator.userAgentData.brands.map(function (b) { return b.brand + '/' + b.version; }).join(',') : 'none'");
        report("Client hints brands updated to custom value: " + brands, String.valueOf(brands).contains("VlxBrand/9"));
        browser.userAgentAsync("").get(10, TimeUnit.SECONDS);

        // Save web page
        Path saved = workDir("vlx-save").resolve("page.mhtml");
        boolean ok = browser.saveWebPageAsync(saved, saved.getParent(), SavePageType.MHTML).get(20, TimeUnit.SECONDS);
        String mhtml = Files.exists(saved) ? Files.readString(saved) : "";
        report("saveWebPageAsync saves MHTML: " + mhtml.length() + " chars", ok && mhtml.contains("MIME-Version"));
        Path htmlFile = saved.getParent().resolve("page.html");
        browser.saveWebPageAsync(htmlFile, saved.getParent(), SavePageType.ONLY_HTML).get(20, TimeUnit.SECONDS);
        report("saveWebPageAsync saves ONLY_HTML", Files.readString(htmlFile).toLowerCase().contains("<html"));

        // Default font size and color theme preference
        browser.defaultFontSize(io.vlinx.webview.ui.FontSizeInPixels.of(24)).get(10, TimeUnit.SECONDS);
        load(browser, server.url("/blank"));
        Object fontSize = js(browser, "getComputedStyle(document.body).fontSize");
        report("Setting defaultFontSize to 24 updates body fontSize to " + fontSize, "24px".equals(fontSize));
        browser.defaultFontSize(io.vlinx.webview.ui.FontSizeInPixels.of(16)).get(10, TimeUnit.SECONDS);
        browser.theme(Theme.DARK).get(10, TimeUnit.SECONDS);
        report("Setting theme to DARK satisfies prefers-color-scheme: dark",
                Boolean.TRUE.equals(js(browser, "matchMedia('(prefers-color-scheme: dark)').matches")));
        browser.theme(Theme.SYSTEM).get(10, TimeUnit.SECONDS);

        // WebRTC IP handling policy backed by preferences
        browser.webRtcIpHandlingPolicy(WebRtcIpHandlingPolicy.DISABLE_NON_PROXIED_UDP).get(10, TimeUnit.SECONDS);
        report("WebRTC IP handling policy writes and reads back",
                browser.webRtcIpHandlingPolicy().get(10, TimeUnit.SECONDS) == WebRtcIpHandlingPolicy.DISABLE_NON_PROXIED_UDP);
        browser.webRtcIpHandlingPolicy(WebRtcIpHandlingPolicy.DEFAULT).get(10, TimeUnit.SECONDS);

        // Frame enumeration
        var focused = browser.focusedFrameAsync().get(10, TimeUnit.SECONDS);
        var all = browser.allFrames().get(10, TimeUnit.SECONDS);
        report("focusedFrame is main frame; allFrames count=" + all.size() + " with main frame first",
                focused.isPresent() && focused.get().isMainFrame() && !all.isEmpty() && all.get(0).isMainFrame());

        // Engine-level options: timezone, DNS preferences, renderer hang timeout
        Browser custom = launchWithEngine(host, server.url("/blank"), EngineOptions.builder()
                .timeZone(java.time.ZoneId.of("Asia/Tokyo"))
                .dnsOverHttpsDisabled(true)
                .dnsQuickCheckDisabled(true)
                .rendererHangTimeout(java.time.Duration.ofSeconds(20))
                .build());
        try {
            report("Time zone option takes effect: Intl timeZone is " + js(custom, "Intl.DateTimeFormat().resolvedOptions().timeZone"),
                    "Asia/Tokyo".equals(js(custom, "Intl.DateTimeFormat().resolvedOptions().timeZone")));
            String doh = custom.network().preferenceValue("dns_over_https.mode").get(10, TimeUnit.SECONDS);
            report("DNS over HTTPS disabled: dns_over_https.mode preference is '" + doh + "'", "off".equals(doh));
        } finally {
            custom.close();
        }
        String missing = null;
        // Path string uses the platform's native separator (e.g. \no\such\vlxhost on Windows)
        Path absent = Path.of("/no/such/vlxhost");
        try {
            Browser.launch(BrowserOptions.builder().hostExecutable(absent).url("about:blank").build());
        } catch (MissingDependencyException e) {
            missing = e.getMessage();
        }
        report("Missing host executable throws MissingDependencyException: " + abbreviateText(missing),
                missing != null && missing.contains(absent.toString()));
    }

    private static void checkEventsAndInjection(Path host, Browser browser, ExtrasTestServer server)
            throws Exception {
        System.out.println("\n20. Events, Callback Parameters, and Injection");

        // Injection: JS executes before page scripts; CSS attaches to document head
        browser.injectJs("window.__injected = 'yes'; window.__injectedAt = document.readyState;").get(5, TimeUnit.SECONDS);
        browser.injectCss("body { background-color: rgb(1, 2, 3) !important; }").get(5, TimeUnit.SECONDS);
        java.util.concurrent.CopyOnWriteArrayList<BrowserEvent> seen = new java.util.concurrent.CopyOnWriteArrayList<>();
        java.util.function.Consumer<BrowserEvent> collector = seen::add;
        browser.addListener(collector);
        load(browser, server.url("/blank"));
        report("Injected JS executed in page context prior to document parsing (readyState="
                        + js(browser, "window.__injectedAt") + ")",
                "yes".equals(js(browser, "window.__injected")) && "loading".equals(js(browser, "window.__injectedAt")));
        report("Injected CSS took effect: body backgroundColor is " + js(browser, "getComputedStyle(document.body).backgroundColor"),
                "rgb(1, 2, 3)".equals(js(browser, "getComputedStyle(document.body).backgroundColor")));
        browser.clearInjections().get(5, TimeUnit.SECONDS);
        load(browser, server.url("/blank"));
        report("Injections no longer apply on subsequent loads after clearInjections()",
                js(browser, "window.__injected") == null);

        // Frame-level load events and navigation events
        boolean navStarted = seen.stream().anyMatch(e -> e instanceof BrowserEvent.NavigationStarted n && n.isInMainFrame() && !n.isSameDocument());
        boolean frameStarted = seen.stream().anyMatch(e -> e instanceof BrowserEvent.FrameLoadStarted f && f.frame().isMainFrame());
        boolean docLoaded = seen.stream().anyMatch(e -> e instanceof BrowserEvent.FrameDocumentLoadFinished f && f.frame().isMainFrame());
        boolean frameFinished = seen.stream().anyMatch(e -> e instanceof BrowserEvent.FrameLoadFinished f && f.frame().isMainFrame());
        boolean navFinished = seen.stream().anyMatch(e -> e instanceof BrowserEvent.NavigationFinished n && n.isInMainFrame() && n.hasCommitted() && !n.isSameDocument());
        report("Single navigation emitted NavigationStarted, FrameLoadStarted, FrameDocumentLoadFinished, FrameLoadFinished, and NavigationFinished",
                navStarted && frameStarted && docLoaded && frameFinished && navFinished);
        seen.clear();
        js(browser, "history.pushState({}, '', '/blank?pushed=1'); true");
        Thread.sleep(300);
        js(browser, "location.hash = '#anchor'; true");
        Thread.sleep(300);
        List<BrowserEvent.NavigationFinished> sameDoc = seen.stream()
                .filter(e -> e instanceof BrowserEvent.NavigationFinished n && n.isSameDocument())
                .map(e -> (BrowserEvent.NavigationFinished) e).toList();
        report("pushState and hash change each emitted same-document NavigationFinished, with fragment flag set on hash change: " + sameDoc.size(),
                sameDoc.size() == 2 && !sameDoc.get(0).isFragmentNavigation() && sameDoc.get(1).isFragmentNavigation());
        seen.clear();
        browser.navigate(server.url("/blank?stop=1"));
        browser.stopLoad().get(5, TimeUnit.SECONDS);
        Thread.sleep(300);
        report("Received NavigationStopped after stopLoad()",
                seen.stream().anyMatch(e -> e instanceof BrowserEvent.NavigationStopped));
        load(browser, server.url("/blank"));

        // Context menu parameters: link text, frame, charset
        js(browser, "(function () { var a = document.createElement('a'); a.id = 'lnk'; a.href = '/blank'; a.textContent = 'Link Text';"
                + " document.body.appendChild(a); })(); true");
        Thread.sleep(300);
        var rect = browser.mainFrame().orElseThrow().document().orElseThrow().findElementById("lnk").orElseThrow().boundingClientRect();
        BrowserEvent.ContextMenuRequested menu = null;
        // Right-clicks immediately after DOM insertion can occasionally miss while the renderer composites its first frame; retry up to 3 times
        for (int attempt = 0; attempt < 3 && menu == null; attempt++) {
            seen.clear();
            rightClick(browser, rect.x() + rect.width() / 2, rect.y() + rect.height() / 2);
            Thread.sleep(700);
            menu = seen.stream()
                    .filter(e -> e instanceof BrowserEvent.ContextMenuRequested)
                    .map(e -> (BrowserEvent.ContextMenuRequested) e).findFirst().orElse(null);
        }
        System.out.println("    (diag) context menu event: " + (menu == null ? "not received" : menu.params()));
        report("Context menu params include linkText '" + (menu == null ? "" : menu.params().linkText()) + "', frame, and charset "
                        + (menu == null ? "" : menu.params().frameCharset()),
                menu != null && "Link Text".equals(menu.params().linkText()) && menu.params().isMainFrame()
                        && menu.params().frameOf().isPresent() && !menu.params().frameCharset().isEmpty());

        // Frame on permission request: matches main frame when same-origin
        List<PermissionRequest> requests = new CopyOnWriteArrayList<>();
        browser.permissions().setHandler(request -> {
            requests.add(request);
            return PermissionResponse.deny();
        }).get(5, TimeUnit.SECONDS);
        // Use localhost rather than 127.0.0.1 because earlier sections already granted permissions on 127.0.0.1
        load(browser, server.url("/permission").replace("127.0.0.1", "localhost"));
        click(browser, 100, 90);    // Notification request button
        Thread.sleep(2000);
        System.out.println("    (diag) permission requests: " + requests);
        report("Permission request carries main frame reference (same-origin)",
                !requests.isEmpty() && requests.get(0).frameOf().isPresent() && requests.get(0).frameOf().get().isMainFrame());
        // window.open position/size propagated to event; openPopup spawns a new Browser under REPORT policy
        seen.clear();
        // Trigger window.open from a real button click so the popup blocker does not suppress it
        js(browser, "(function () { var btn = document.createElement('button'); btn.id = 'popbtn'; btn.textContent = 'Open';"
                + " btn.style.cssText = 'position:fixed;left:10px;top:10px;width:80px;height:40px';"
                + " btn.onclick = function () { window.open('/blank?popup=1', '_blank', 'width=320,height=240'); };"
                + " document.body.appendChild(btn); })(); true");
        Thread.sleep(200);
        browser.sendMouseMove(50, 30, 0).get(5, TimeUnit.SECONDS);
        browser.sendMousePress(50, 30, io.vlinx.webview.MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
        browser.sendMouseRelease(50, 30, io.vlinx.webview.MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
        Thread.sleep(800);
        BrowserEvent.OpenUrlRequested popupRequest = seen.stream()
                .filter(e -> e instanceof BrowserEvent.OpenUrlRequested)
                .map(e -> (BrowserEvent.OpenUrlRequested) e).findFirst().orElse(null);
        report("window.open dimensions propagated to OpenUrlRequested: "
                        + (popupRequest == null ? "not received" : popupRequest.initialBoundsOf()),
                popupRequest != null && popupRequest.initialBoundsOf().isPresent()
                        && popupRequest.initialBoundsOf().get().width() == 320
                        && popupRequest.initialBoundsOf().get().height() == 240);
        if (popupRequest != null) {
            Browser popup = browser.openPopup(popupRequest);
            try {
                for (int i = 0; i < 100 && !popup.url().contains("popup=1"); i++) {
                    Thread.sleep(100);
                }
                report("openPopup spawned a new Browser instance at target URL: " + popup.url(),
                        popup.url().contains("popup=1"));
            } finally {
                popup.close();
            }
        }
        load(browser, server.url("/blank"));

        // External protocol: mailto: is blocked from launching external apps and reported via ExternalAppRequested
        seen.clear();
        js(browser, "location.href = 'mailto:someone@example.com'; true");
        Thread.sleep(800);
        BrowserEvent.ExternalAppRequested external = seen.stream()
                .filter(e -> e instanceof BrowserEvent.ExternalAppRequested)
                .map(e -> (BrowserEvent.ExternalAppRequested) e).findFirst().orElse(null);
        report("Navigating to mailto: emits ExternalAppRequested: " + (external == null ? "not received" : external.url()),
                external != null && external.url().startsWith("mailto:someone") && external.frame().isMainFrame()
                        && !external.title().isEmpty());

        browser.permissions().setHandler(null).get(5, TimeUnit.SECONDS);
        browser.removeListener(collector);
    }

    private static void checkProfilesPrintDevTools(Path host, Browser browser, ExtrasTestServer server)
            throws Exception {
        System.out.println("\n21. User Profiles, Printer Capabilities, and DevTools Window");

        // User profiles: cookies persist across instances sharing a profile; incognito profiles discard them
        Profiles profiles = Profiles.at(workDir("vlx-profiles"));
        for (Profile old : profiles.list()) {
            if ("Test Profile".equals(old.name())) {
                profiles.delete(old);
            }
        }
        Profile work = profiles.newProfile("Test Profile");
        report("Newly created profile is listed, with default profile first",
                profiles.list().get(0).isDefault() && profiles.list().stream().anyMatch(p -> p == work));
        Browser first = Browser.launch(BrowserOptions.builder().hostExecutable(host).url(server.url("/blank"))
                .size(400, 300).profile(work).inheritHostOutput(Boolean.getBoolean("vlxwebview.hostLog")).build());
        try {
            waitLoaded(first);
            report("Profile.browsers() contains the running instance", work.browsers().contains(first));
            String refused = null;
            try {
                Browser.launch(BrowserOptions.builder().hostExecutable(host).url(server.url("/blank")).profile(work).build());
            } catch (IllegalStateException e) {
                refused = e.getMessage();
            }
            report("Same profile cannot be used concurrently by a second instance: " + abbreviateText(refused),
                    refused != null);
            // Set max-age so the cookie is persistent rather than a session-only cookie
            js(first, "document.cookie = 'profileCookie=kept; path=/; max-age=3600'; true");
            first.network().cookies().flush().get(5, TimeUnit.SECONDS);
            ProfilePreferences prefs = work.preferences();
            prefs.enableCaretBrowsingAsync().get(5, TimeUnit.SECONDS);
            report("Profile preference: caret browsing enabled", prefs.isCaretBrowsingEnabledAsync().get(5, TimeUnit.SECONDS));
            prefs.disableNetworkPredictionAsync().get(5, TimeUnit.SECONDS);
            report("Profile preference: network prediction disabled", !prefs.isNetworkPredictionEnabledAsync().get(5, TimeUnit.SECONDS));
        } finally {
            first.close();
        }
        report("Profile.browsers() is empty after closing instance", work.browsers().isEmpty());
        Browser second = Browser.launch(BrowserOptions.builder().hostExecutable(host).url(server.url("/blank"))
                .size(400, 300).profile(work).inheritHostOutput(Boolean.getBoolean("vlxwebview.hostLog")).build());
        try {
            waitLoaded(second);
            report("Subsequent instance on same profile retains cookie: " + js(second, "document.cookie"),
                    String.valueOf(js(second, "document.cookie")).contains("profileCookie=kept"));
        } finally {
            second.close();
        }
        Profile incognito = profiles.newIncognitoProfile("Incognito Test");
        Browser ghost = Browser.launch(BrowserOptions.builder().hostExecutable(host).url(server.url("/blank"))
                .size(400, 300).profile(incognito).inheritHostOutput(Boolean.getBoolean("vlxwebview.hostLog")).build());
        try {
            waitLoaded(ghost);
            js(ghost, "document.cookie = 'ghost=1; path=/; max-age=3600'; true");
        } finally {
            ghost.close();
        }
        Browser ghostAgain = Browser.launch(BrowserOptions.builder().hostExecutable(host).url(server.url("/blank"))
                .size(400, 300).profile(incognito).inheritHostOutput(Boolean.getBoolean("vlxwebview.hostLog")).build());
        try {
            waitLoaded(ghostAgain);
            report("Incognito profile discards cookies when instance closes: " + js(ghostAgain, "document.cookie"),
                    !String.valueOf(js(ghostAgain, "document.cookie")).contains("ghost=1"));
        } finally {
            ghostAgain.close();
        }
        profiles.delete(work);
        profiles.delete(incognito);
        report("Deleted profile directory is removed from disk and list()",
                !Files.exists(work.directory()) && profiles.list().stream().noneMatch(p -> p == work));

        // Printer capabilities: inspect details when at least one printer is configured on the host
        var printers = browser.printers().list();
        if (printers.isEmpty()) {
            System.out.println("    (No system printers configured; verified capability listing did not throw)");
        } else {
            var caps = printers.get(0).capabilities();
            System.out.println("    (diag) capabilities of " + printers.get(0).deviceName() + ": " + caps);
            report("Printer capabilities readable: duplexModes=" + caps.duplexModes()
                            + ", paperSizes=" + caps.paperSizes().size(),
                    !caps.duplexModes().isEmpty());
        }

        // DevTools window: show, query, close
        browser.showDevTools().get(10, TimeUnit.SECONDS);
        Thread.sleep(1500);
        boolean shown = browser.hasDevTools().get(5, TimeUnit.SECONDS);
        browser.closeDevTools().get(10, TimeUnit.SECONDS);
        Thread.sleep(800);
        boolean closed = !browser.hasDevTools().get(5, TimeUnit.SECONDS);
        report("showDevTools opens DevTools window and closeDevTools closes it", shown && closed);
    }

    private static void waitLoaded(Browser browser) throws Exception {
        for (int i = 0; i < 100; i++) {
            Object state = null;
            try {
                state = js(browser, "document.readyState");
            } catch (Exception ignored) {
                // Renderer not ready yet
            }
            if ("complete".equals(state)) {
                return;
            }
            Thread.sleep(100);
        }
    }

    private static void checkCasting(Browser browser, ExtrasTestServer server) throws Exception {
        System.out.println("\n22. Media Casting (receiver discovery depends on local network)");

        var casting = browser.mediaCasting();
        List<io.vlinx.webview.cast.event.CastEvent> castEvents = new CopyOnWriteArrayList<>();
        casting.addListener(castEvents::add);
        if (!io.vlinx.webview.EngineOptions.defaults().isMediaRoutingEnabled()) {  // Instance launched with default options
            // Media routing is disabled by default: touching the engine router directly would trigger
            // an assertion crash, so the host must detect this upfront and reject cleanly without crashing.
            String refused;
            try {
                casting.refresh().get(10, TimeUnit.SECONDS);
                refused = null;
            } catch (java.util.concurrent.ExecutionException e) {
                refused = String.valueOf(e.getCause().getMessage());
            }
            report("Casting explicitly reports unavailable when media routing is disabled, while host stays alive: " + refused,
                    refused != null && refused.contains("Media routing is unavailable") && browser.isAlive());
            return;
        }
        casting.refresh().get(10, TimeUnit.SECONDS);
        report("Media routing active; refreshing receiver list succeeds", true);
        Thread.sleep(5000);
        var receivers = casting.listFromEngine().get(10, TimeUnit.SECONDS);
        System.out.println("    (diag) discovered " + receivers.size() + " receiver(s): " + receivers
                + ", events=" + castEvents.size());
        report("Receiver list retrieved (" + receivers.size() + " found)", receivers != null);
        String rejected = null;
        try {
            casting.startPresentation(new io.vlinx.webview.cast.MediaReceiver[0].length == 0
                            ? receivers.stream().findFirst().orElse(null) : null,
                    io.vlinx.webview.cast.MediaSource.defaultMediaReceiver()).get(30, TimeUnit.SECONDS);
        } catch (NullPointerException e) {
            rejected = "No receiver available";
        } catch (java.util.concurrent.ExecutionException e) {
            rejected = String.valueOf(e.getCause());
        }
        if (receivers.isEmpty()) {
            System.out.println("    (No receivers on LAN; session creation check skipped: " + rejected + ")");
        } else {
            var sessions = casting.castSessions();
            System.out.println("    (diag) presentation session result: " + (rejected == null ? sessions : rejected));
            report("Starting presentation on first receiver produces an explicit outcome (session or typed failure)",
                    rejected == null ? !sessions.isEmpty() : rejected.contains("CastSessionStartFailedException"));
            for (var session : sessions) {
                session.stop().get(10, TimeUnit.SECONDS);
            }
        }
        casting.removeListener(castEvents::add);
    }

    private static Browser launchWithEngine(Path host, String url, EngineOptions engine)
            throws Exception {
        CompletableFuture<Void> loaded = new CompletableFuture<>();
        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(host)
                .url(url)
                .size(800, 600)
                .engine(engine)
                .inheritHostOutput(Boolean.getBoolean("vlxwebview.hostLog"))
                .listener(event -> {
                    if (event instanceof BrowserEvent.LoadFinished) {
                        loaded.complete(null);
                    }
                })
                .build());
        loaded.get(30, TimeUnit.SECONDS);
        Thread.sleep(400);
        return browser;
    }

    // ---------------------------------------------------------------- 18. Screen Capture

    /**
     * Screen capture: verifies the permission callback plumbing ({@code DISPLAY_CAPTURE} requests
     * reach the permission handler and can be granted or denied).
     *
     * <p>Whether actual video frames are delivered after granting permission depends on whether
     * OS-level screen recording permission has been granted to the host binary. Both {@code granted:...}
     * (OS permission granted) and {@code failed:...} (OS permission denied) confirm that the
     * engine permission pipeline completed cleanly.
     */
    private static void reportCaptureLimit(Browser browser, ExtrasTestServer server)
            throws Exception {
        System.out.println("\n18. Screen Capture (frame delivery depends on OS screen recording permission)");
        List<Boolean> asked = new CopyOnWriteArrayList<>();
        browser.permissions().setHandler(request -> {
            if (request.types().contains(PermissionType.DISPLAY_CAPTURE)) {
                asked.add(true);
            }
            return PermissionResponse.grant();
        }).get(5, TimeUnit.SECONDS);

        load(browser, server.url("/capture"));
        click(browser, 100, 30);
        Thread.sleep(5000);
        String result = String.valueOf(js(browser, "window.__vlxCapture || '(no result)'"));
        report("Permission handler invoked when page requests display capture", !asked.isEmpty());
        System.out.println("  Page result after granting permission: " + result);
        if (result.startsWith("failed")) {
            System.out.println("  -> OS screen recording permission not granted on this machine (not an engine limitation).");
        } else {
            System.out.println("  -> OS screen recording permission granted; display stream acquired.");
        }
        report("After granting permission, page either acquires stream or receives OS permission failure",
                result.startsWith("failed") || result.startsWith("granted"));
        browser.permissions().setHandler(null).get(5, TimeUnit.SECONDS);
    }

    // ---------------------------------------------------------------- Helpers

    private static String fetchRawHtml(ExtrasTestServer server, String path) throws Exception {
        try (var in = java.net.URI.create(server.url(path)).toURL().openStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String extractPattern(String text, String regex) {
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile(regex).matcher(text);
        if (!matcher.find()) {
            throw new IllegalStateException("Pattern not found: " + regex);
        }
        return matcher.group(1);
    }

    private static String extractJsStringArg(String text, String prefixRegex) {
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile(prefixRegex + "(?:'((?:\\\\.|[^'\\\\])*)'|\"((?:\\\\.|[^\"\\\\])*)\")")
                .matcher(text);
        if (!matcher.find()) {
            throw new IllegalStateException("JS string literal not found after: " + prefixRegex);
        }
        String raw = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
        return raw.replace("\\'", "'").replace("\\\"", "\"").replace("\\\\", "\\");
    }

    /** Spot-checks start, middle, and end offsets: byte i must equal {@code 'A' + i % 26}. */
    private static boolean contentLooksRight(Path file) {
        try {
            byte[] bytes = Files.readAllBytes(file);
            for (int at : new int[]{0, bytes.length / 2, bytes.length - 1}) {
                if (bytes[at] != (byte) ('A' + (at % 26))) {
                    return false;
                }
            }
            return true;
        } catch (java.io.IOException e) {
            return false;
        }
    }

    private static long sizeOf(Path file) {
        try {
            return Files.size(file);
        } catch (java.io.IOException e) {
            return -1;
        }
    }

    private static Download lastDownload(Browser browser) {
        List<Download> all = browser.downloads().list();
        return all.get(all.size() - 1);
    }

    private static boolean isPdf(Path file) {
        try {
            byte[] head = new byte[5];
            try (var in = Files.newInputStream(file)) {
                return in.read(head) == 5 && new String(head, StandardCharsets.ISO_8859_1)
                        .equals("%PDF-");
            }
        } catch (java.io.IOException e) {
            return false;
        }
    }

    /**
     * Reads the PDF page count from the page tree root {@code /Count} entry per the PDF specification.
     *
     * <p>Avoids counting {@code /Type /Page} substrings, which would falsely match {@code /Type /Pages}
     * and miss compressed object streams.
     */
    private static int pageCount(Path pdf) {
        try {
            String text = new String(Files.readAllBytes(pdf), StandardCharsets.ISO_8859_1);
            java.util.regex.Matcher matcher =
                    java.util.regex.Pattern.compile("/Count\\s+(\\d+)").matcher(text);
            return matcher.find() ? Integer.parseInt(matcher.group(1)) : -1;
        } catch (java.io.IOException e) {
            return -1;
        }
    }

    /** Checks whether the PDF {@code /MediaBox} matches the expected dimensions in PostScript points (1/72 inch). */
    private static boolean mediaBoxIs(Path pdf, double width, double height) {
        try {
            String text = new String(Files.readAllBytes(pdf), StandardCharsets.ISO_8859_1);
            java.util.regex.Matcher matcher = java.util.regex.Pattern
                    .compile("/MediaBox\\s*\\[\\s*0\\s+0\\s+([\\d.]+)\\s+([\\d.]+)")
                    .matcher(text);
            if (!matcher.find()) {
                return false;
            }
            return Math.abs(Double.parseDouble(matcher.group(1)) - width) < 1.5
                    && Math.abs(Double.parseDouble(matcher.group(2)) - height) < 1.5;
        } catch (java.io.IOException e) {
            return false;
        }
    }

    private static void deleteRecursively(Path dir) throws Exception {
        if (!Files.exists(dir)) {
            return;
        }
        try (var walk = Files.walk(dir)) {
            for (Path path : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    /** Polls until {@code condition} holds or {@code millis} elapses; returns {@code true} if satisfied. */
    private static boolean waitUntil(java.util.function.BooleanSupplier condition, long millis)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + millis;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            Thread.sleep(100);
        }
        return condition.getAsBoolean();
    }

    private static boolean near(double actual, double expected) {
        return Math.abs(actual - expected) < 0.01;
    }

    private static double number(Browser browser, String code) throws Exception {
        Object value = js(browser, code);
        return value instanceof Number number ? number.doubleValue() : Double.NaN;
    }

    /** Searches all regular files under {@code directory} for {@code text}; records unreadable files without aborting. */
    private static boolean scanFor(Path directory, String text, List<String> unreadable) throws java.io.IOException {
        boolean found = false;
        try (var tree = Files.walk(directory)) {
            for (Path file : tree.filter(Files::isRegularFile).toList()) {
                try {
                    if (new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1).contains(text)) {
                        found = true;
                    }
                } catch (java.io.IOException e) {
                    unreadable.add(directory.relativize(file).toString());
                }
            }
        }
        return found;
    }

    private static Object js(Browser browser, String code) throws Exception {
        return browser.executeJavaScript(code).get(15, TimeUnit.SECONDS);
    }

    /**
     * Fetches a URL from within the page context and returns its response body text.
     *
     * <p>Assigns the resolved body to a window property and polls it because {@code executeJavaScript}
     * returns the Promise object itself rather than awaiting its fulfillment value.
     */
    private static String fetchText(Browser browser, String url) throws Exception {
        browser.executeJavaScript("window.__vlxFetch = null;"
                + " fetch('" + url + "').then(r => r.text()).then(t => { window.__vlxFetch = t; })")
                .get(15, TimeUnit.SECONDS);
        for (int i = 0; i < 60; i++) {
            Thread.sleep(100);
            Object value = js(browser, "window.__vlxFetch");
            if (value != null) {
                return String.valueOf(value);
            }
        }
        return "(timed out)";
    }

    private static void rightClick(Browser browser, int x, int y) throws Exception {
        browser.sendMouseMove(x, y, 0).get(5, TimeUnit.SECONDS);
        browser.sendMousePress(x, y, MouseButton.RIGHT, 1, 0).get(5, TimeUnit.SECONDS);
        Thread.sleep(60);
        browser.sendMouseRelease(x, y, MouseButton.RIGHT, 1, 0).get(5, TimeUnit.SECONDS);
    }

    private static void click(Browser browser, int x, int y) throws Exception {
        browser.sendMouseMove(x, y, 0).get(5, TimeUnit.SECONDS);
        browser.sendMousePress(x, y, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
        Thread.sleep(60);
        browser.sendMouseRelease(x, y, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
    }

    private static void load(Browser browser, String url) throws Exception {
        CompletableFuture<Void> done = new CompletableFuture<>();
        java.util.function.Consumer<BrowserEvent> listener = new java.util.function.Consumer<>() {
            @Override
            public void accept(BrowserEvent event) {
                if (event instanceof BrowserEvent.LoadFinished) {
                    done.complete(null);
                    browser.removeListener(this);
                }
            }
        };
        browser.addListener(listener);
        browser.navigate(url).get(5, TimeUnit.SECONDS);
        done.get(30, TimeUnit.SECONDS);
        Thread.sleep(250);
    }

    private static Browser launch(Path host, String url) throws Exception {
        CompletableFuture<Void> loaded = new CompletableFuture<>();
        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(host)
                .url(url)
                .size(1024, 768)
                .inheritHostOutput(Boolean.getBoolean("vlxwebview.hostLog"))
                .listener(event -> {
                    if (event instanceof BrowserEvent.LoadFinished) {
                        loaded.complete(null);
                    }
                })
                .build());
        loaded.get(30, TimeUnit.SECONDS);
        Thread.sleep(300);
        return browser;
    }

    private static String abbreviateText(Object value) {
        String text = String.valueOf(value).replaceAll("\\s+", " ").trim();
        return text.length() > 90 ? text.substring(0, 90) + "..." : text;
    }

    /** Creates a clean scratch directory under {@code ~/Temp} rather than the OS temp directory. */
    private static Path workDir(String name) throws Exception {
        Path dir = Path.of(System.getProperty("user.home"), "Temp", name);
        if (Files.exists(dir)) {
            try (var walk = Files.walk(dir)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (java.io.IOException ignored) {
                        // Leave locked remnants in place; will not affect current run
                    }
                });
            }
        }
        Files.createDirectories(dir);
        return dir;
    }

    private static void report(String what, boolean ok) {
        System.out.println((ok ? "  [PASS] " : "  [FAIL] ") + what);
        if (!ok) {
            failures.add(what);
        }
    }

    private ExtrasAcceptance() {
    }
}
