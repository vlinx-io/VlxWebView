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
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * Diagnostic probe exploring screen capture capabilities across screens, windows, system audio,
 * engine defaults, cancellation, programmatic stop, microphone permissions, and resolution constraints.
 *
 * <pre>
 * java -cp target/classes -Dvlxwebview.host=&lt;path-to-vlxhost&gt; \
 *      io.vlinx.webview.demo.CaptureProbe
 * </pre>
 *
 * <p>Prints observed behavior and OS permission status without failing assertions; automated
 * pass/fail verification lives in {@link CaptureAcceptance}.
 */
public final class CaptureProbe {

    private static final Path OUTPUT_DIR =
            Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-capture");

    public static void main(String[] args) throws Exception {
        Path host = BrowserOptions.defaultHostExecutable();
        if (host == null) {
            System.err.println("Host executable not found; specify via -Dvlxwebview.host=<path>");
            System.exit(2);
        }
        Path page = writePage();
        Browser browser = launch(host, page.toUri().toString());
        List<String> events = new CopyOnWriteArrayList<>();
        browser.screenCapture().addObserver(event -> events.add(describe(event)));

        try {
            CaptureSources sources = probeSources(browser);
            probeScreen(browser, sources, events);
            probeWindow(browser, sources, events);
            probeAudio(browser, sources, events);
            probeEngineDefault(browser, events);
            probeCancel(browser, events);
            probeStop(browser, sources, events);
            probeMicrophone(browser);
            probeResolution(browser, sources, events);
        } finally {
            browser.close();
        }
    }

    /** 1. List available sources and OS Screen Recording permission status. */
    private static CaptureSources probeSources(Browser browser) throws Exception {
        System.out.println("\n===== 1. Available sources");
        boolean permitted = browser.screenCapture().screenRecordingPermitted()
                .get(5, TimeUnit.SECONDS);
        System.out.println("  OS Screen Recording permission: " + (permitted ? "granted" : "not granted"));

        CaptureSources sources = browser.screenCapture().sources().get(5, TimeUnit.SECONDS);
        System.out.println("  Screens: " + sources.screens().size() + ", windows: "
                + sources.applicationWindows().size() + ", browser tabs: "
                + sources.browsers().size());
        for (CaptureSource screen : sources.screens()) {
            System.out.println("    Screen: " + screen.id() + "  " + screen.name()
                    + "  " + screen.width() + "x" + screen.height());
        }
        int shown = 0;
        for (CaptureSource window : sources.applicationWindows()) {
            System.out.println("    Window: " + window.id() + "  " + window.describe()
                    + "  " + window.width() + "x" + window.height());
            if (++shown >= 6) {
                System.out.println("    (showing first 6 windows only)");
                break;
            }
        }
        return sources;
    }

    /** 2. Select a display screen and inspect captured frames. */
    private static void probeScreen(Browser browser, CaptureSources sources, List<String> events)
            throws Exception {
        System.out.println("\n===== 2. Select a screen");
        if (sources.screens().isEmpty()) {
            System.out.println("  No screens enumerated; skipping");
            return;
        }
        CaptureSource screen = sources.screens().get(0);
        System.out.println("  Selected: " + screen.id() + " " + screen.name());
        runOnce(browser, screen, AudioCaptureMode.IGNORE, false, events);
    }

    /** 3. Select an application window. */
    private static void probeWindow(Browser browser, CaptureSources sources, List<String> events)
            throws Exception {
        System.out.println("\n===== 3. Select an application window");
        List<CaptureSource> windows = sources.applicationWindows();
        if (windows.isEmpty()) {
            System.out.println("  No windows enumerated; skipping");
            return;
        }
        // Prefer the largest window so color sampling is less likely to hit uniform whitespace.
        CaptureSource window = windows.stream()
                .max((a, b) -> Integer.compare(a.width() * a.height(), b.width() * b.height()))
                .orElse(windows.get(0));
        System.out.println("  Selected: " + window.id() + " " + window.describe()
                + "  " + window.width() + "x" + window.height());
        runOnce(browser, window, AudioCaptureMode.IGNORE, false, events);
    }

    /** 4. Request system audio alongside video. */
    private static void probeAudio(Browser browser, CaptureSources sources, List<String> events)
            throws Exception {
        System.out.println("\n===== 4. Capture video with system audio");
        if (sources.screens().isEmpty()) {
            System.out.println("  No screens enumerated; skipping");
            return;
        }
        runOnce(browser, sources.screens().get(0), AudioCaptureMode.CAPTURE, true, events);
    }

    /** 5. Delegate source selection to the engine default. */
    private static void probeEngineDefault(Browser browser, List<String> events) throws Exception {
        System.out.println("\n===== 5. Engine default selection");
        browser.screenCapture().setHandler(request -> CaptureDecision.engineDefault())
                .get(5, TimeUnit.SECONDS);
        report(browser, false, events);
    }

    /** 6. Cancel the capture request and inspect the error seen by the page. */
    private static void probeCancel(Browser browser, List<String> events) throws Exception {
        System.out.println("\n===== 6. Cancel request");
        browser.screenCapture().setHandler(request -> CaptureDecision.cancel())
                .get(5, TimeUnit.SECONDS);
        report(browser, false, events);
    }

    /** 7. Stop an active session from Java and verify page track termination. */
    private static void probeStop(Browser browser, CaptureSources sources, List<String> events)
            throws Exception {
        System.out.println("\n===== 7. Stop session from Java");
        if (sources.screens().isEmpty()) {
            System.out.println("  No screens enumerated; skipping");
            return;
        }
        CaptureSource screen = sources.screens().get(0);
        browser.screenCapture().setHandler(
                request -> CaptureDecision.selectSource(screen, AudioCaptureMode.IGNORE))
                .get(5, TimeUnit.SECONDS);
        events.clear();
        long before = sequence(browser);
        js(browser, "window.__cap.go(false)");
        System.out.println("  Capture result: " + awaitResult(browser, before));
        System.out.println("  Page track states after start: " + js(browser, "window.__cap.trackStates()"));
        List<CaptureSession> live = browser.screenCapture().list();
        System.out.println("  Active sessions in Java: " + live.size());
        if (live.isEmpty()) {
            System.out.println("  No active session to stop; skipping");
            return;
        }
        CaptureSession newest = live.stream()
                .max((a, b) -> Long.compare(a.id(), b.id())).orElseThrow();
        newest.stop().get(5, TimeUnit.SECONDS);
        Thread.sleep(1000);
        System.out.println("  Page track states after stop: " + js(browser, "window.__cap.trackStates()"));
        System.out.println("  Active sessions in Java after stop: " + browser.screenCapture().list().size());
        System.out.println("  Observed events: " + events);
    }

    /**
     * 8. Probe plain microphone capture via {@code getUserMedia({ audio: true })} to distinguish
     * process-level audio permission denials from system loopback audio limitations.
     */
    private static void probeMicrophone(Browser browser) throws Exception {
        System.out.println("\n===== 8. Plain microphone capture");
        browser.permissions().setHandler(
                request -> io.vlinx.webview.permission.PermissionResponse.grant())
                .get(5, TimeUnit.SECONDS);
        js(browser, "window.__cap.mic()");
        for (int i = 0; i < 40; i++) {
            Thread.sleep(500);
            Object done = js(browser, "window.__cap.micResult !== null");
            if (Boolean.TRUE.equals(done)) {
                break;
            }
        }
        System.out.println("  Result: " + js(browser, "JSON.stringify(window.__cap.micResult)"));
        browser.permissions().setHandler(null).get(5, TimeUnit.SECONDS);
    }

    /** 9. Request explicit high-resolution video constraints (1920x1080) from the page. */
    private static void probeResolution(Browser browser, CaptureSources sources,
                                        List<String> events) throws Exception {
        System.out.println("\n===== 9. Request higher resolution (1920x1080)");
        if (sources.screens().isEmpty()) {
            System.out.println("  No screens enumerated; skipping");
            return;
        }
        CaptureSource screen = sources.screens().get(0);
        browser.screenCapture().setHandler(
                request -> CaptureDecision.selectSource(screen, AudioCaptureMode.IGNORE))
                .get(5, TimeUnit.SECONDS);
        events.clear();
        long before = sequence(browser);
        js(browser, "window.__cap.goSized(1920, 1080)");
        System.out.println("  Requested 1920x1080, actual result: " + awaitResult(browser, before));
        stopAll(browser);
    }

    /** Configures the handler, triggers a single capture in the page, and prints observations. */
    private static void runOnce(Browser browser, CaptureSource source, AudioCaptureMode audio,
                                boolean wantAudio, List<String> events) throws Exception {
        browser.screenCapture().setHandler(
                request -> {
                    System.out.println("  Handler invoked: url=" + request.url()
                            + ", audioRequested=" + request.audioCaptureRequested()
                            + ", sourceCount=" + request.sources().all().size()
                            + ", screenRecordingPermitted=" + request.sources().screenRecordingPermitted());
                    return CaptureDecision.selectSource(source, audio);
                }).get(5, TimeUnit.SECONDS);
        report(browser, wantAudio, events);
    }

    /** Triggers capture in the page, prints results and events, and stops tracks afterward. */
    private static void report(Browser browser, boolean wantAudio, List<String> events)
            throws Exception {
        events.clear();
        long before = sequence(browser);
        js(browser, "window.__cap.go(" + wantAudio + ")");
        System.out.println("  Page result: " + awaitResult(browser, before));
        System.out.println("  Events received: " + events);
        stopAll(browser);
    }

    /** Polls until the current capture attempt finishes decoding and sampling in the page. */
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

    /** Reads the monotonic capture sequence counter in the page. */
    private static long sequence(Browser browser) throws Exception {
        return ((Number) js(browser, "window.__cap.seq")).longValue();
    }

    /** Stops active tracks and allows brief engine teardown time before the next capture. */
    private static void stopAll(Browser browser) throws Exception {
        js(browser, "window.__cap.stopAll()");
        Thread.sleep(1500);
    }

    private static String describe(CaptureEvent event) {
        if (event instanceof CaptureEvent.Started started) {
            return "Started[" + started.session().id() + " " + started.session().source().name()
                    + (started.session().audioCaptured() ? " +audio" : "") + "]";
        }
        CaptureEvent.Stopped stopped = (CaptureEvent.Stopped) event;
        return "Stopped[" + stopped.session().id()
                + (stopped.reason().isEmpty() ? "" : " " + stopped.reason()) + "]";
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

    /** Writes the probe HTML page that draws captured video onto a canvas to sample distinct pixel colors. */
    private static Path writePage() throws Exception {
        Files.createDirectories(OUTPUT_DIR);
        String html = """
                <!doctype html><meta charset="utf-8"><title>Screen Capture Probe</title>
                <video id="v" autoplay muted playsinline></video>
                <canvas id="c" width="160" height="120"></canvas>
                <script>
                window.__cap = {
                  seq: 0,
                  result: null,
                  micResult: null,
                  stream: null,
                  async mic() {
                    this.micResult = null;
                    try {
                      const stream = await navigator.mediaDevices.getUserMedia({ audio: true });
                      this.micResult = { stage: 'streaming',
                                         audio: stream.getAudioTracks().length,
                                         label: stream.getAudioTracks().map(t => t.label).join('|') };
                      stream.getTracks().forEach(t => t.stop());
                    } catch (error) {
                      this.micResult = { stage: 'failed', name: error.name,
                                         message: String(error.message || error) };
                    }
                  },
                  async goSized(width, height) {
                    return this.go(false, { width: { ideal: width },
                                            height: { ideal: height } });
                  },
                  async go(wantAudio, videoConstraints) {
                    this.seq++;
                    this.result = { stage: 'started' };
                    try {
                      const stream = await navigator.mediaDevices.getDisplayMedia(
                          { video: videoConstraints || true, audio: !!wantAudio });
                      this.stream = stream;
                      const video = document.getElementById('v');
                      video.srcObject = stream;
                      await video.play().catch(() => {});
                      const track = stream.getVideoTracks()[0];
                      // Wait until the first frame is decoded before sampling pixel colors.
                      let waited = 0;
                      while (waited < 8000 && (video.readyState < 2 || !video.videoWidth)) {
                        await new Promise(done => setTimeout(done, 200));
                        waited += 200;
                      }
                      await new Promise(done => setTimeout(done, 800));
                      const settings = track ? track.getSettings() : {};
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
                      this.result = {
                        stage: 'streaming',
                        video: stream.getVideoTracks().length,
                        audio: stream.getAudioTracks().length,
                        audioLabel: stream.getAudioTracks().map(t => t.label).join('|'),
                        label: track ? track.label : '',
                        width: settings.width || 0,
                        height: settings.height || 0,
                        frameRate: settings.frameRate || 0,
                        readyState: video.readyState,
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
        Path page = OUTPUT_DIR.resolve("probe.html");
        Files.writeString(page, html, StandardCharsets.UTF_8);
        return page;
    }

    private CaptureProbe() {
    }
}
