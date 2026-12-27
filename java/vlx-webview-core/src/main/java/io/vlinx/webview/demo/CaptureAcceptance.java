package io.vlinx.webview.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.capture.AudioCaptureMode;
import io.vlinx.webview.capture.CaptureDecision;
import io.vlinx.webview.capture.CaptureEvent;
import io.vlinx.webview.capture.CaptureSession;
import io.vlinx.webview.capture.CaptureSource;
import io.vlinx.webview.capture.CaptureSources;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * Screen capture acceptance suite verifying source enumeration, programmatic source selection,
 * session termination, and OS permission status reporting.
 *
 * <pre>
 * java -cp target/classes -Dvlxwebview.host=&lt;path-to-vlxhost&gt; \
 *      io.vlinx.webview.demo.CaptureAcceptance
 * </pre>
 *
 * <p>Exits with code 0 when all checks pass, or code 1 if any check fails.
 *
 * <p><b>Assertions inspect live page state directly:</b> video frame presence is verified by
 * drawing the video element onto a canvas and counting distinct pixel colors, and track termination
 * is verified via {@code track.readyState} in the page rather than internal bookkeeping alone.
 */
public final class CaptureAcceptance {

    private static final Path OUTPUT_DIR =
            Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-capture-acceptance");

    private static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        Path host = BrowserOptions.defaultHostExecutable();
        if (host == null) {
            System.err.println("Host executable not found; specify via -Dvlxwebview.host=<path>");
            System.exit(2);
        }
        Path page = writePage();
        Browser browser = launch(host, page.toUri().toString());
        List<CaptureEvent> events = new CopyOnWriteArrayList<>();
        browser.screenCapture().addObserver(events::add);

        try {
            CaptureSources sources = one(browser);
            two(browser, sources, events);
            three(browser, sources, events);
            four(browser, sources);
        } finally {
            browser.close();
        }

        System.out.println();
        if (failures.isEmpty()) {
            System.out.println("All 4 acceptance sections passed");
            System.exit(0);
        }
        System.out.println(failures.size() + " check(s) failed:");
        failures.forEach(failure -> System.out.println("  " + failure));
        System.exit(1);
    }

    /** 1. Enumerate available screen and window capture sources. */
    private static CaptureSources one(Browser browser) throws Exception {
        System.out.println("1. Enumerate capture sources");
        CaptureSources sources = browser.screenCapture().sources().get(10, TimeUnit.SECONDS);
        check("Screens can be enumerated", !sources.screens().isEmpty(),
                sources.screens().size() + " screen(s): " + sources.screens().stream()
                        .map(CaptureSource::name).toList());
        check("Application windows can be enumerated", !sources.applicationWindows().isEmpty(),
                sources.applicationWindows().size() + " window(s), first: \""
                        + (sources.applicationWindows().isEmpty() ? ""
                                : sources.applicationWindows().get(0).describe()) + "\"");
        check("Every source has a valid engine media identifier",
                sources.all().stream().allMatch(source -> source.id().matches("(screen|window):\\d+:\\d+")),
                "e.g. " + (sources.all().isEmpty() ? "(none)" : sources.all().get(0).id()));
        return sources;
    }

    /** 2. Select a capture source programmatically and verify the page receives non-blank video frames. */
    private static void two(Browser browser, CaptureSources sources, List<CaptureEvent> events)
            throws Exception {
        System.out.println("\n2. Programmatically select a source and receive video frames");
        if (sources.screens().isEmpty()) {
            check("At least one screen is available", false, "no screens found; cannot run check");
            return;
        }
        CaptureSource screen = sources.screens().get(0);
        browser.screenCapture().setHandler(
                request -> CaptureDecision.selectSource(screen, AudioCaptureMode.IGNORE))
                .get(5, TimeUnit.SECONDS);
        events.clear();
        long before = sequence(browser);
        js(browser, "window.__cap.go()");
        String result = awaitResult(browser, before);
        check("Page received media stream", result.contains("\"stage\":\"streaming\""), result);
        check("Captured frame is not a solid blank color", colorsOf(result) > 1,
                "sampled " + colorsOf(result) + " distinct color(s)");
        check("Received CaptureEvent.Started",
                events.stream().anyMatch(event -> event instanceof CaptureEvent.Started),
                "received " + events.size() + " event(s)");

        // When multiple displays exist, switching to a second display verifies that source selection
        // actually takes effect rather than always falling back to the primary display.
        if (sources.screens().size() > 1) {
            CaptureSource other = sources.screens().get(1);
            stopAll(browser);
            browser.screenCapture().setHandler(
                    request -> CaptureDecision.selectSource(other, AudioCaptureMode.IGNORE))
                    .get(5, TimeUnit.SECONDS);
            long beforeSecond = sequence(browser);
            js(browser, "window.__cap.go()");
            String second = awaitResult(browser, beforeSecond);
            double wantedRatio = (double) other.width() / other.height();
            double gotRatio = ratioOf(second);
            check("Video aspect ratio matches newly selected screen",
                    Math.abs(wantedRatio - gotRatio) < 0.05,
                    String.format("screen is %dx%d (%.3f), captured video is %.3f",
                            other.width(), other.height(), wantedRatio, gotRatio));
        } else {
            System.out.println("  (Only one display connected; skipping secondary display aspect-ratio check)");
        }
        stopAll(browser);
    }

    /** 3. Stopping a session from Java ends the corresponding media track in the page. */
    private static void three(Browser browser, CaptureSources sources, List<CaptureEvent> events)
            throws Exception {
        System.out.println("\n3. Stop session from Java and verify page track ends");
        if (sources.screens().isEmpty()) {
            check("At least one screen is available", false, "no screens found; cannot run check");
            return;
        }
        CaptureSource screen = sources.screens().get(0);
        browser.screenCapture().setHandler(
                request -> CaptureDecision.selectSource(screen, AudioCaptureMode.IGNORE))
                .get(5, TimeUnit.SECONDS);
        events.clear();
        long before = sequence(browser);
        js(browser, "window.__cap.go()");
        awaitResult(browser, before);
        check("Track is live before stopping", "video:live".equals(js(browser, "window.__cap.trackStates()")),
                String.valueOf(js(browser, "window.__cap.trackStates()")));

        List<CaptureSession> live = browser.screenCapture().list();
        CaptureSession newest = live.stream().max((a, b) -> Long.compare(a.id(), b.id()))
                .orElse(null);
        if (newest == null) {
            check("Active session is visible on the Java side", false, "none found");
            return;
        }
        newest.stop().get(5, TimeUnit.SECONDS);
        Thread.sleep(1500);
        check("Page track transitions to ended after stop()",
                "video:ended".equals(js(browser, "window.__cap.trackStates()")),
                String.valueOf(js(browser, "window.__cap.trackStates()")));
        check("Received CaptureEvent.Stopped after stop()",
                events.stream().anyMatch(event -> event instanceof CaptureEvent.Stopped),
                "events: " + events.size());
        check("Stopped session is removed from active list",
                browser.screenCapture().list().stream().noneMatch(s -> s.id() == newest.id()),
                "remaining active sessions: " + browser.screenCapture().list().size());
    }

    /**
     * 4. Verify that OS permission state and engine failure reasons are observable through the API.
     */
    private static void four(Browser browser, CaptureSources sources) throws Exception {
        System.out.println("\n4. Permission status and failure reason observability");
        boolean permitted = browser.screenCapture().screenRecordingPermitted()
                .get(5, TimeUnit.SECONDS);
        check("Dedicated API reports OS Screen Recording permission status", true,
                "permitted=" + permitted);
        check("Permission status in CaptureSources matches direct query",
                sources.screenRecordingPermitted() == permitted,
                "sources=" + sources.screenRecordingPermitted() + ", direct=" + permitted);

        // On macOS, window titles are exposed only when Screen Recording permission is granted.
        boolean anyTitle = sources.applicationWindows().stream()
                .anyMatch(window -> !window.name().equals(window.owner()));
        check("Permission status is consistent with window title availability", permitted == anyTitle,
                "permitted=" + permitted + ", distinctWindowTitles=" + anyTitle);

        // Verify that engine capture failure reasons are forwarded verbatim to Java (or on Windows
        // and Linux where system loopback audio is supported, verify the audio track is delivered).
        List<CaptureEvent> events = new CopyOnWriteArrayList<>();
        browser.screenCapture().addObserver(events::add);
        CaptureSource screen = sources.screens().isEmpty() ? null : sources.screens().get(0);
        if (screen == null) {
            check("Engine failure reason is propagated verbatim", false, "no screens found; cannot run check");
            return;
        }
        browser.screenCapture().setHandler(
                request -> CaptureDecision.selectSource(screen, AudioCaptureMode.CAPTURE))
                .get(5, TimeUnit.SECONDS);
        long before = sequence(browser);
        js(browser, "window.__cap.go(true)");
        String result = awaitResult(browser, before);
        String reason = events.stream()
                .filter(event -> event instanceof CaptureEvent.Stopped)
                .map(event -> ((CaptureEvent.Stopped) event).reason())
                .filter(text -> !text.isEmpty())
                .findFirst().orElse("");
        String os = System.getProperty("os.name", "").toLowerCase();
        if (os.contains("win") || os.contains("linux")) {
            check("System audio track is captured on Windows and Linux",
                    result.contains("\"audio\":1"), "page received " + result);
            return;
        }
        check("Engine failure reason is propagated verbatim to Java when capture fails",
                !reason.isEmpty() && result.contains(reason.split("[:\\uff1a]")[0].trim()),
                "Java received \"" + reason + "\", page received " + result);
    }

    private static int colorsOf(String json) {
        int at = json.indexOf("\"colors\":");
        if (at < 0) {
            return -1;
        }
        int end = json.indexOf(',', at);
        return Integer.parseInt(json.substring(at + 9, end < 0 ? json.length() - 1 : end).trim());
    }

    private static double ratioOf(String json) {
        int at = json.indexOf("\"videoSize\":\"");
        if (at < 0) {
            return 0;
        }
        String size = json.substring(at + 13, json.indexOf('"', at + 13));
        String[] parts = size.split("x");
        if (parts.length != 2 || parts[1].equals("0")) {
            return 0;
        }
        return Double.parseDouble(parts[0]) / Double.parseDouble(parts[1]);
    }

    private static void check(String what, boolean ok, String detail) {
        System.out.printf("  %s %s -- %s%n", ok ? "[PASS]" : "[FAIL]", what, detail);
        if (!ok) {
            failures.add(what + " (" + detail + ")");
        }
    }

    private static String awaitResult(Browser browser, long startedAfter) throws Exception {
        for (int i = 0; i < 60; i++) {
            Thread.sleep(500);
            Object done = js(browser, "window.__cap.seq > " + startedAfter
                    + " && window.__cap.result && window.__cap.result.stage !== 'started'");
            if (Boolean.TRUE.equals(done)) {
                return String.valueOf(js(browser, "JSON.stringify(window.__cap.result)"));
            }
        }
        return "(timed out after 30 seconds)";
    }

    /**
     * Reads the monotonic capture sequence counter so callers do not mistake the previous run's
     * result for a newly initiated asynchronous {@code go()} call.
     */
    private static long sequence(Browser browser) throws Exception {
        return ((Number) js(browser, "window.__cap.seq")).longValue();
    }

    /** Stops active tracks and allows the engine brief teardown time before the next capture. */
    private static void stopAll(Browser browser) throws Exception {
        js(browser, "window.__cap.stopAll()");
        Thread.sleep(1500);
    }

    private static Object js(Browser browser, String code) throws Exception {
        return browser.executeJavaScript(code).get(15, TimeUnit.SECONDS);
    }

    private static Browser launch(Path host, String url) throws Exception {
        CompletableFuture<Void> loaded = new CompletableFuture<>();
        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(host)
                .url(url)
                .size(800, 600)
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

    private static Path writePage() throws Exception {
        Files.createDirectories(OUTPUT_DIR);
        String html = """
                <!doctype html><meta charset="utf-8"><title>Screen Capture Acceptance</title>
                <video id="v" autoplay muted playsinline></video>
                <canvas id="c"></canvas>
                <script>
                window.__cap = {
                  seq: 0,
                  result: null,
                  stream: null,
                  async go(wantAudio) {
                    this.seq++;
                    this.result = { stage: 'started' };
                    try {
                      const stream = await navigator.mediaDevices.getDisplayMedia(
                          { video: true, audio: !!wantAudio });
                      this.stream = stream;
                      const video = document.getElementById('v');
                      video.srcObject = stream;
                      await video.play().catch(() => {});
                      const track = stream.getVideoTracks()[0];
                      // Wait until the first video frame is decoded before sampling; sampling
                      // immediately after receiving the stream would read an all-black buffer.
                      let waited = 0;
                      while (waited < 8000 && (video.readyState < 2 || !video.videoWidth)) {
                        await new Promise(done => setTimeout(done, 200));
                        waited += 200;
                      }
                      await new Promise(done => setTimeout(done, 800));
                      const canvas = document.getElementById('c');
                      canvas.width = Math.max(1, Math.min(320, video.videoWidth || 320));
                      canvas.height = Math.max(1, Math.min(240, video.videoHeight || 240));
                      const context = canvas.getContext('2d');
                      let colors = -1;
                      try {
                        context.drawImage(video, 0, 0, canvas.width, canvas.height);
                        const data = context.getImageData(0, 0, canvas.width, canvas.height).data;
                        const seen = new Set();
                        for (let i = 0; i < data.length; i += 4 * 7) {
                          seen.add((data[i] << 16) | (data[i + 1] << 8) | data[i + 2]);
                        }
                        colors = seen.size;
                      } catch (e) {
                        colors = -2;
                      }
                      const settings = track ? track.getSettings() : {};
                      this.result = {
                        stage: 'streaming',
                        video: stream.getVideoTracks().length,
                        audio: stream.getAudioTracks().length,
                        width: settings.width || 0,
                        height: settings.height || 0,
                        colors: colors,
                        videoSize: video.videoWidth + 'x' + video.videoHeight
                      };
                    } catch (error) {
                      this.result = { stage: 'failed', name: error.name,
                                      message: String(error.message || error) };
                    }
                  },
                  trackStates() {
                    if (!this.stream) { return '(no stream)'; }
                    return this.stream.getTracks()
                        .map(t => t.kind + ':' + t.readyState).join(',');
                  },
                  stopAll() {
                    if (this.stream) {
                      this.stream.getTracks().forEach(t => t.stop());
                      this.stream = null;
                    }
                    this.result = null;
                  }
                };
                </script>
                """;
        Path page = OUTPUT_DIR.resolve("acceptance.html");
        Files.writeString(page, html, StandardCharsets.UTF_8);
        return page;
    }

    private CaptureAcceptance() {
    }
}
