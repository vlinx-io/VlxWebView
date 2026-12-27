package io.vlinx.webview.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.MouseButton;
import io.vlinx.webview.permission.PermissionRequest;
import io.vlinx.webview.permission.PermissionResponse;
import io.vlinx.webview.search.FindOptions;
import io.vlinx.webview.search.FindResult;
import io.vlinx.webview.zoom.ZoomLevel;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Exploratory probe for peripheral browser features: inspects which engine callbacks and behaviors
 * fire in off-screen rendering mode.
 *
 * <p>Used during development to verify real CEF callback semantics in off-screen mode before
 * finalizing API contracts, avoiding dead APIs backed by read-only or inactive hooks.
 *
 * <pre>
 * java -cp target/classes -Dvlxwebview.host=&lt;path to vlxhost&gt; \
 *      io.vlinx.webview.demo.ExtrasProbe
 * </pre>
 *
 * <p>Prints observed behavior only without making pass/fail assertions; automated verification
 * lives in {@link ExtrasAcceptance}.
 */
public final class ExtrasProbe {

    public static void main(String[] args) throws Exception {
        Path host = BrowserOptions.defaultHostExecutable();
        if (host == null) {
            System.err.println("Host executable not found; specify via -Dvlxwebview.host=<path>");
            System.exit(2);
        }

        try (ExtrasTestServer server = new ExtrasTestServer()) {
            System.out.println("Local server: " + server.base());
            Browser browser = launch(host, server.url("/"));
            try {
                probeZoom(browser, server);
                probeFind(browser, server);
                probeFullscreen(browser, server);
                probePermission(browser, server);
                probeDownload(browser, server);
                probePrint(browser, server);
                probeContextMenu(browser, server);
                probePdfViewer(browser, server);
                probeAudio(browser, server);
                probeMediaDevices(browser, server);
                probeCapture(browser, server);
            } finally {
                browser.close();
            }
        }
    }

    private static void probeZoom(Browser browser, ExtrasTestServer server) throws Exception {
        System.out.println("\n===== Zoom");
        List<String> changes = new ArrayList<>();
        browser.zoom().addObserver(level -> changes.add(level.toString()));

        System.out.println("Initial level: " + browser.zoom().levelAsync().get(5, TimeUnit.SECONDS));
        System.out.println("Initial " + metrics(browser));

        browser.zoom().levelAsync(ZoomLevel.P_150).get(5, TimeUnit.SECONDS);
        Thread.sleep(300);
        System.out.println("After setting 150%, read back level: " + browser.zoom().levelAsync().get(5, TimeUnit.SECONDS));
        System.out.println("After setting 150%, " + metrics(browser));

        browser.zoom().inAsync().get(5, TimeUnit.SECONDS);
        System.out.println("Step zoom in: " + browser.zoom().levelAsync().get(5, TimeUnit.SECONDS));
        browser.zoom().outAsync().get(5, TimeUnit.SECONDS);
        System.out.println("Step zoom out: " + browser.zoom().levelAsync().get(5, TimeUnit.SECONDS));

        // Switch to a different origin and back to see whether zoom level is remembered per origin
        load(browser, server.otherOriginBase() + "/other");
        System.out.println("Switched to localhost origin: " + browser.zoom().levelAsync().get(5, TimeUnit.SECONDS));
        load(browser, server.url("/"));
        System.out.println("Switched back to 127.0.0.1: " + browser.zoom().levelAsync().get(5, TimeUnit.SECONDS)
                + ", " + metrics(browser));

        browser.zoom().resetAsync().get(5, TimeUnit.SECONDS);
        System.out.println("After reset: " + browser.zoom().levelAsync().get(5, TimeUnit.SECONDS)
                + ", " + metrics(browser));
        System.out.println("Zoom events observed: " + changes);
    }

    private static void probeFind(Browser browser, ExtrasTestServer server) throws Exception {
        System.out.println("\n===== Find in Page");
        load(browser, server.url("/find"));

        List<String> updates = new ArrayList<>();
        FindResult result = browser.textFinder()
                .find(ExtrasTestServer.FIND_WORD, FindOptions.defaults(),
                        r -> updates.add(r.numberOfMatches() + "/" + r.selectedMatch()
                                + (r.searching() ? " scanning" : " done")))
                .get(15, TimeUnit.SECONDS);
        System.out.println("Actual occurrences in page: " + ExtrasTestServer.FIND_COUNT);
        System.out.println("Find result: matches=" + result.numberOfMatches()
                + ", selected=" + result.selectedMatch() + ", rect=" + result.selection());
        System.out.println("Intermediate updates: " + updates);

        FindResult next = browser.textFinder().find(ExtrasTestServer.FIND_WORD)
                .get(15, TimeUnit.SECONDS);
        System.out.println("Find again, selected match: " + next.selectedMatch());

        FindResult upper = browser.textFinder()
                .find(ExtrasTestServer.FIND_WORD_UPPER, new FindOptions(true, false))
                .get(15, TimeUnit.SECONDS);
        System.out.println("Case-sensitive find for uppercase token: matches=" + upper.numberOfMatches());

        browser.textFinder().stopFindingAndClearSelection().get(5, TimeUnit.SECONDS);
        System.out.println("Stopped finding");
    }

    private static void probeFullscreen(Browser browser, ExtrasTestServer server) throws Exception {
        System.out.println("\n===== Fullscreen");
        load(browser, server.url("/fullscreen"));
        List<String> events = new ArrayList<>();
        browser.fullScreen().addObserver(on -> events.add(on ? "enter" : "exit"));

        click(browser, 100, 160);   // Button sits below the stage box
        Thread.sleep(1000);
        System.out.println("Callbacks received: " + events);
        System.out.println("isFullScreen(): " + browser.fullScreen().isFullScreen());
        System.out.println("Page document.fullscreenElement: " + js(browser, "!!document.fullscreenElement"));
        System.out.println("Page error: " + js(browser, "window.__vlxFullscreenError || '(none)'"));

        browser.fullScreen().exitAsync().get(5, TimeUnit.SECONDS);
        Thread.sleep(500);
        System.out.println("After exit() callbacks: " + events
                + ", isFullScreen()=" + browser.fullScreen().isFullScreen()
                + ", page=" + js(browser, "!!document.fullscreenElement"));
    }

    private static void probePermission(Browser browser, ExtrasTestServer server) throws Exception {
        System.out.println("\n===== Permissions");
        load(browser, server.url("/permission"));
        List<String> seen = new ArrayList<>();
        browser.permissions().setHandler(request -> {
            seen.add(request.origin() + " wants " + request.types()
                    + (request.mediaAccess() ? " (media access)" : " (permission prompt)"));
            return PermissionResponse.grant();
        }).get(5, TimeUnit.SECONDS);

        click(browser, 100, 30);    // Geolocation
        Thread.sleep(3000);
        System.out.println("After clicking geolocation, requests received: " + seen);
        System.out.println("Page result: " + js(browser, "window.__vlxGeo || '(pending)'"));

        click(browser, 100, 90);    // Notifications
        Thread.sleep(2000);
        System.out.println("After clicking notifications, requests received: " + seen);
        System.out.println("Page result: " + js(browser, "window.__vlxNotify || '(pending)'"));

        click(browser, 100, 150);   // Camera & microphone
        Thread.sleep(2500);
        System.out.println("After clicking camera, requests received: " + seen);
        System.out.println("Page result: " + js(browser, "window.__vlxMedia || '(pending)'"));
    }

    private static void probeDownload(Browser browser, ExtrasTestServer server) throws Exception {
        System.out.println("\n===== Downloads");
        java.nio.file.Path dir = java.nio.file.Path.of(System.getProperty("user.home"),
                "Temp", "vlx-webview-step4", "downloads");
        java.nio.file.Files.createDirectories(dir);

        List<String> events = new java.util.concurrent.CopyOnWriteArrayList<>();
        browser.downloads().addObserver(event -> events.add(event.getClass().getSimpleName()
                + " " + event.download().receivedBytes() + "/" + event.download().totalBytes()));
        browser.downloads().setHandler(download -> {
            System.out.println("  Handler invoked: " + download.target());
            return io.vlinx.webview.download.DownloadDecision.saveTo(
                    dir.resolve(download.target().suggestedFileName()));
        }).get(5, TimeUnit.SECONDS);

        load(browser, server.url("/downloadpage"));
        click(browser, 100, 30);   // Small file
        Thread.sleep(3000);
        System.out.println("  Event sequence (up to 12): "
                + events.subList(0, Math.min(12, events.size())));
        java.nio.file.Path small = dir.resolve("small.bin");
        System.out.println("  File exists: " + java.nio.file.Files.exists(small)
                + ", size=" + (java.nio.file.Files.exists(small)
                        ? java.nio.file.Files.size(small) : -1));
        System.out.println("  list() count: " + browser.downloads().list().size());

        // Slow download: test pause, resume, cancel
        events.clear();
        click(browser, 100, 90);
        Thread.sleep(1200);
        List<io.vlinx.webview.download.Download> all = browser.downloads().list();
        io.vlinx.webview.download.Download slow = all.get(all.size() - 1);
        System.out.println("  Slow download current state: " + slow);
        slow.pauseAsync().get(5, TimeUnit.SECONDS);
        Thread.sleep(800);
        long atPause = slow.receivedBytes();
        Thread.sleep(1200);
        System.out.println("  After pause isPaused=" + slow.isPaused()
                + ", bytes " + atPause + " -> " + slow.receivedBytes());
        slow.resumeAsync().get(5, TimeUnit.SECONDS);
        Thread.sleep(1200);
        System.out.println("  After resume bytes=" + slow.receivedBytes());
        slow.cancelAsync().get(5, TimeUnit.SECONDS);
        Thread.sleep(800);
        System.out.println("  After cancel state=" + slow.state());
    }

    private static void probePrint(Browser browser, ExtrasTestServer server) throws Exception {
        System.out.println("\n===== Print");
        java.nio.file.Path dir = java.nio.file.Path.of(System.getProperty("user.home"),
                "Temp", "vlx-webview-step4", "print");
        java.nio.file.Files.createDirectories(dir);
        load(browser, server.url("/print"));

        java.nio.file.Path portrait = dir.resolve("portrait.pdf");
        browser.printers().pdfPrinter().print(portrait,
                io.vlinx.webview.print.PageLayout.defaults()
                        .withPaperSize(io.vlinx.webview.print.PaperSize.A4))
                .get(60, TimeUnit.SECONDS);
        System.out.println("  Portrait A4: " + java.nio.file.Files.size(portrait) + " bytes");

        java.nio.file.Path landscape = dir.resolve("landscape.pdf");
        browser.printers().pdfPrinter().print(landscape,
                io.vlinx.webview.print.PageLayout.defaults()
                        .withPaperSize(io.vlinx.webview.print.PaperSize.A4)
                        .withOrientation(io.vlinx.webview.print.Orientation.LANDSCAPE))
                .get(60, TimeUnit.SECONDS);
        System.out.println("  Landscape A4: " + java.nio.file.Files.size(landscape) + " bytes");

        java.nio.file.Path onePage = dir.resolve("one.pdf");
        browser.printers().pdfPrinter().print(onePage,
                io.vlinx.webview.print.PageLayout.defaults().withPageRanges("2"))
                .get(60, TimeUnit.SECONDS);
        System.out.println("  Page 2 only: " + java.nio.file.Files.size(onePage) + " bytes");

        for (java.nio.file.Path pdf : List.of(portrait, landscape, onePage)) {
            String text = new String(java.nio.file.Files.readAllBytes(pdf),
                    java.nio.charset.StandardCharsets.ISO_8859_1);
            System.out.println("  " + pdf.getFileName()
                    + " '/Type /Page' count=" + countOf(text, "/Type /Page")
                    + ", '/Type/Page' count=" + countOf(text, "/Type/Page")
                    + ", MediaBox=" + firstMatch(text, "/MediaBox")
                    + ", Count=" + firstMatch(text, "/Count"));
        }

        System.out.println("  System printers: " + browser.printers().list());
        System.out.println("  Default printer: " + browser.printers().defaultPrinter());
    }

    private static void probeContextMenu(Browser browser, ExtrasTestServer server)
            throws Exception {
        System.out.println("\n===== Context Menu Model");
        load(browser, server.url("/find"));
        browser.contextMenu().provideModel(true).get(5, TimeUnit.SECONDS);
        List<io.vlinx.webview.menu.ContextMenu> menus =
                new java.util.concurrent.CopyOnWriteArrayList<>();
        browser.contextMenu().setHandler(menu -> {
            menus.add(menu);
            return io.vlinx.webview.menu.MenuChoice.cancel();
        }).get(5, TimeUnit.SECONDS);

        // Right-click on plain text first
        rightClick(browser, 100, 30);
        Thread.sleep(1200);
        System.out.println("  Menu on plain text: " + (menus.isEmpty() ? "(none)" : menus.get(0).items()));

        // Select text and right-click again; Copy etc. should appear
        js(browser, "const r = document.createRange();"
                + " r.selectNodeContents(document.querySelector('p'));"
                + " const s = window.getSelection(); s.removeAllRanges(); s.addRange(r);");
        Thread.sleep(300);
        menus.clear();
        rightClick(browser, 100, 30);
        Thread.sleep(1200);
        System.out.println("  Menu with selection: " + (menus.isEmpty() ? "(none)" : menus.get(0).items()));

        browser.contextMenu().provideModel(false).get(5, TimeUnit.SECONDS);
    }

    private static void probePdfViewer(Browser browser, ExtrasTestServer server) throws Exception {
        System.out.println("\n===== Built-in PDF Viewer");
        java.nio.file.Path dir = java.nio.file.Path.of(System.getProperty("user.home"),
                "Temp", "vlx-webview-step4", "pdfviewer");
        java.nio.file.Files.createDirectories(dir);
        browser.downloads().setHandler(download ->
                io.vlinx.webview.download.DownloadDecision.saveTo(
                        dir.resolve(download.target().suggestedFileName()))).get(5, TimeUnit.SECONDS);

        System.out.println("  Enabled by default: " + browser.pdfViewer().isEnabled());
        load(browser, server.url("/pdf"));
        System.out.println("  When enabled, URL=" + browser.url()
                + ", embed count=" + js(browser, "document.querySelectorAll('embed').length")
                + ", title=" + browser.title());

        browser.pdfViewer().disable().get(5, TimeUnit.SECONDS);
        int before = browser.downloads().list().size();
        browser.navigate(server.url("/pdf")).get(5, TimeUnit.SECONDS);
        Thread.sleep(3000);
        System.out.println("  After disabling, downloads " + before + " -> "
                + browser.downloads().list().size()
                + ", file 'pdf' exists=" + java.nio.file.Files.exists(dir.resolve("pdf")));
        for (java.nio.file.Path p : java.nio.file.Files.list(dir).toList()) {
            System.out.println("    Saved file: " + p.getFileName() + " " + java.nio.file.Files.size(p));
        }
        browser.pdfViewer().enable().get(5, TimeUnit.SECONDS);
        browser.downloads().setHandler(null).get(5, TimeUnit.SECONDS);
    }

    private static void probeAudio(Browser browser, ExtrasTestServer server) throws Exception {
        System.out.println("\n===== Audio");
        List<String> events = new java.util.concurrent.CopyOnWriteArrayList<>();
        browser.audio().addObserver(event -> events.add(String.valueOf(event)));

        System.out.println("  Without playback observation, isPlaying=" + browser.audio().isPlaying());
        browser.audio().observePlayback(true).get(5, TimeUnit.SECONDS);
        System.out.println("  Observation enabled: " + browser.audio().isObservingPlayback());

        load(browser, server.url("/media"));
        click(browser, 100, 30);
        Thread.sleep(3000);
        System.out.println("  After clicking play, isPlaying=" + browser.audio().isPlaying()
                + ", events=" + events);
        System.out.println("  Page AudioContext state: " + js(browser, "window.__vlxAudioState"));

        browser.audio().mute().get(5, TimeUnit.SECONDS);
        System.out.println("  After mute, isMuted=" + browser.audio().isMuted()
                + ", isPlaying=" + browser.audio().isPlaying());
        browser.audio().unmute().get(5, TimeUnit.SECONDS);
        System.out.println("  After unmute, isMuted=" + browser.audio().isMuted());

        browser.audio().observePlayback(false).get(5, TimeUnit.SECONDS);
    }

    private static void probeMediaDevices(Browser browser, ExtrasTestServer server)
            throws Exception {
        System.out.println("\n===== Media Devices");
        load(browser, server.url("/permission"));
        browser.permissions().setHandler(null).get(5, TimeUnit.SECONDS);
        System.out.println("  Before granting permission: " + browser.mediaDevices().list().get(20, TimeUnit.SECONDS));

        browser.permissions().setHandler(request -> PermissionResponse.grant())
                .get(5, TimeUnit.SECONDS);
        click(browser, 100, 150);
        Thread.sleep(3000);
        System.out.println("  After granting permission: " + browser.mediaDevices().list().get(20, TimeUnit.SECONDS));
        System.out.println("  Cameras only: "
                + browser.mediaDevices()
                        .list(io.vlinx.webview.media.MediaDeviceType.VIDEO_INPUT)
                        .get(20, TimeUnit.SECONDS));
    }

    private static void probeCapture(Browser browser, ExtrasTestServer server) throws Exception {
        System.out.println("\n===== Screen Capture");
        List<String> seen = new java.util.concurrent.CopyOnWriteArrayList<>();
        browser.permissions().setHandler(request -> {
            seen.add(String.valueOf(request.types()) + (request.mediaAccess() ? " media" : " prompt"));
            return PermissionResponse.grant();
        }).get(5, TimeUnit.SECONDS);

        load(browser, server.url("/capture"));
        click(browser, 100, 30);
        Thread.sleep(5000);
        System.out.println("  Permission handler received: " + seen);
        System.out.println("  Page result: " + js(browser, "window.__vlxCapture || '(pending)'"));
        browser.permissions().setHandler(null).get(5, TimeUnit.SECONDS);
    }

    private static int countOf(String text, String needle) {
        int count = 0;
        int at = 0;
        while ((at = text.indexOf(needle, at)) >= 0) {
            count++;
            at += needle.length();
        }
        return count;
    }

    private static String firstMatch(String text, String key) {
        int at = text.indexOf(key);
        if (at < 0) {
            return "(none)";
        }
        return text.substring(at, Math.min(text.length(), at + 40)).replace('\n', ' ');
    }

    // ---------------------------------------------------------------- Helpers

    /**
     * Three page metrics that reveal browser zoom changes.
     *
     * <p><b>Do not measure zoom via an element's {@code getBoundingClientRect()}</b>: that returns
     * CSS pixels, and browser zoom alters the ratio between CSS pixels and device pixels while
     * keeping an element's CSS width constant. What changes is the viewport's CSS pixel capacity
     * ({@code innerWidth}) and {@code devicePixelRatio}.
     */
    private static String metrics(Browser browser) throws Exception {
        Object width = js(browser, "window.innerWidth");
        Object ratio = js(browser, "window.devicePixelRatio");
        Object boxWidth = js(browser,
                "document.getElementById('box') ? "
                + "document.getElementById('box').getBoundingClientRect().width : -1");
        return "innerWidth=" + width + ", devicePixelRatio=" + ratio + ", boxWidth=" + boxWidth;
    }

    private static Object js(Browser browser, String code) throws Exception {
        return browser.executeJavaScript(code).get(10, TimeUnit.SECONDS);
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
        Thread.sleep(300);
    }

    private static Browser launch(Path host, String url) throws Exception {
        CompletableFuture<Void> loaded = new CompletableFuture<>();
        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(host)
                .url(url)
                .size(1024, 768)
                .inheritHostOutput(true)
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

    private ExtrasProbe() {
    }
}
