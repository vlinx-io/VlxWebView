package io.vlinx.webview.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.MouseButton;
import io.vlinx.webview.swing.BrowserPanel;

import javax.imageio.ImageIO;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.WindowConstants;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Core Swing acceptance suite verifying multi-instance rendering, click navigation, frame sequence
 * integrity under animation, and host process crash isolation.
 *
 * <pre>
 * java -cp target/classes -Dvlxwebview.host=&lt;path-to-vlxhost&gt; \
 *      io.vlinx.webview.demo.Acceptance
 * </pre>
 *
 * Saves captured PNG snapshots to {@code ~/Temp/vlx-webview-acceptance/} for headless or terminal inspection.
 * Exits with 0 if all checks pass, or 1 if any check fails.
 */
public final class Acceptance {

    private static final Path OUTPUT_DIR =
            Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-acceptance");
    private static final int WIDTH = 1280;
    private static final int HEIGHT = 800;

    private static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        Path host = BrowserOptions.defaultHostExecutable();
        if (host == null) {
            System.err.println("Host executable not found; specify via -Dvlxwebview.host=<path>");
            System.exit(2);
        }
        Files.createDirectories(OUTPUT_DIR);
        Path animation = writeAnimationPage();

        Browser first = Browser.launch(options(host, "https://example.com"));
        Browser second;
        try { second = Browser.launch(options(host, "https://www.iana.org/help/example-domains")); }
        catch (Exception | Error error) {
            try { first.close(); }
            catch (RuntimeException | Error cleanup) { error.addSuppressed(cleanup); }
            throw error;
        }

        AtomicReference<String> firstNavigation = new AtomicReference<>();
        CompletableFuture<Long> secondTerminated = new CompletableFuture<>();
        CompletableFuture<Void> firstLoaded = new CompletableFuture<>();
        CompletableFuture<Void> secondLoaded = new CompletableFuture<>();

        first.addListener(event -> {
            log(first, event);
            if (event instanceof BrowserEvent.LoadFinished) {
                firstLoaded.complete(null);
            }
            if (event instanceof BrowserEvent.LoadStarted started
                    && !started.url().startsWith("https://example.com")) {
                firstNavigation.compareAndSet(null, started.url());
            }
        });
        second.addListener(event -> {
            log(second, event);
            if (event instanceof BrowserEvent.LoadFinished) {
                secondLoaded.complete(null);
            }
            if (event instanceof BrowserEvent.HostTerminated) {
                secondTerminated.complete(System.nanoTime());
            }
        });

        BrowserPanel[] panels = new BrowserPanel[2];
        try {
            panels[0] = openWindow(first, "Acceptance Instance 1");
            BrowserPanel firstPanel = panels[0];
            panels[1] = openWindow(second, "Acceptance Instance 2");
            BrowserPanel secondPanel = panels[1];

            firstLoaded.get(30, TimeUnit.SECONDS);
            secondLoaded.get(30, TimeUnit.SECONDS);
            Thread.sleep(1500);          // Wait for initial frames to settle before capturing snapshots

            // Check 1: Two instances render distinct non-blank pages independently
            BufferedImage firstShot = snapshot(firstPanel, "instance-1.png");
            BufferedImage secondShot = snapshot(secondPanel, "instance-2.png");
            check("Both instances rendered non-blank frames", !isBlank(firstShot) && !isBlank(secondShot));
            check("Two instances rendered distinct pages", !sameImage(firstShot, secondShot));

            // Check 3: Mouse click and navigation work over the binary control protocol.
            // Query the "Learn more" link center dynamically from the DOM rather than hardcoding coordinates,
            // since font metrics and line wrapping vary across platforms.
            String link = String.valueOf(first.executeJavaScript(
                    "(() => { const r = document.querySelector('a').getBoundingClientRect();"
                            + " return Math.round(r.x + r.width / 2) + ',' + Math.round(r.y + r.height / 2); })()")
                    .get(5, TimeUnit.SECONDS));
            System.out.println("Learn more link center at (" + link + ")");
            clickOnPanel(firstPanel, Integer.parseInt(link.split(",")[0]), Integer.parseInt(link.split(",")[1]));
            Thread.sleep(6000);
            BufferedImage afterClick = snapshot(firstPanel, "instance-1-after-click.png");
            check("Clicking link triggered navigation (received LoadStarted for new URL)", firstNavigation.get() != null);
            check("Rendered frame changed after click", !sameImage(firstShot, afterClick));

            first.navigate(animation.toUri().toString()).get(5, TimeUnit.SECONDS);
            Thread.sleep(2000);

            // Check 4: Smooth animation throughput with sequence-number tear detection active
            long framesBefore = firstPanel.framesDisplayed();
            long tornBefore = first.frameBuffer().tornFrames();
            long hostBefore = first.frameBuffer().hostSequence();
            Thread.sleep(5000);
            long rendered = firstPanel.framesDisplayed() - framesBefore;
            long torn = first.frameBuffer().tornFrames() - tornBefore;
            long written = first.frameBuffer().hostSequence() - hostBefore;
            System.out.printf("Animation page over 5 s: host wrote %d frames (%.1f fps), displayed %d frames (%.1f fps), dropped %d torn frames%n",
                    written, written / 5.0, rendered, rendered / 5.0, torn);
            check("Animation frame rate sustained (at least 100 frames over 5 seconds)", rendered >= 100);
            snapshot(firstPanel, "instance-1-animation.png");

            // Check 2: Forcibly killing one host process does not affect the sibling instance
            long killedAt = killHost(second);
            long terminatedAt = secondTerminated.get(5, TimeUnit.SECONDS);
            double latencyMillis = (terminatedAt - killedAt) / 1e6;
            System.out.printf("Received host termination event %.0f ms after forced kill%n", latencyMillis);
            check("Detected host process termination within 1 second", latencyMillis < 1000);
            SwingUtilities.invokeAndWait(secondPanel::close);

            long survivorBefore = firstPanel.framesDisplayed();
            Thread.sleep(2000);
            check("Sibling instance remains unaffected and continues displaying frames",
                    firstPanel.framesDisplayed() > survivorBefore && first.isAlive());
            snapshot(firstPanel, "instance-1-after-peer-killed.png");

            SwingUtilities.invokeAndWait(firstPanel::close);

        } finally {
            try {
                SwingUtilities.invokeAndWait(() -> {
                    Throwable failure = null;
                    for (BrowserPanel panel : panels) {
                        if (panel == null) continue;
                        java.awt.Window window = SwingUtilities.getWindowAncestor(panel);
                        try { panel.close(); }
                        catch (RuntimeException | Error error) {
                            if (failure == null) failure = error;
                            else failure.addSuppressed(error);
                        }
                        try { if (window != null) window.dispose(); }
                        catch (RuntimeException | Error error) {
                            if (failure == null) failure = error;
                            else failure.addSuppressed(error);
                        }
                    }
                    if (failure instanceof RuntimeException error) throw error;
                    if (failure instanceof Error error) throw error;
                });
            } finally {
                try { first.close(); }
                finally { second.close(); }
            }
        }

        System.out.println();
        if (failures.isEmpty()) {
            System.out.println("All acceptance checks passed; snapshots saved in " + OUTPUT_DIR);
            System.exit(0);
        }
        failures.forEach(failure -> System.out.println("[FAIL] " + failure));
        System.exit(1);
    }

    private static BrowserOptions options(Path host, String url) {
        return BrowserOptions.builder()
                .hostExecutable(host)
                .url(url)
                .size(WIDTH, HEIGHT)
                .build();
    }

    /** Forcibly terminates the host process to simulate a crash and returns the timestamp in nanoseconds. */
    private static long killHost(Browser browser) throws IOException, InterruptedException {
        long pid = browser.hostProcessId();
        System.out.println("Forcibly terminating host process " + pid);
        long killedAt = System.nanoTime();
        // Use ProcessHandle rather than the POSIX kill command for cross-platform compatibility
        // (SIGKILL on POSIX, TerminateProcess on Windows).
        ProcessHandle handle = ProcessHandle.of(pid)
                .orElseThrow(() -> new IOException("Host process not found: " + pid));
        handle.destroyForcibly();
        handle.onExit().join();
        return killedAt;
    }

    private static BrowserPanel openWindow(Browser browser, String title) throws Exception {
        CompletableFuture<BrowserPanel> ready = new CompletableFuture<>();
        SwingUtilities.invokeLater(() -> {
            if (ready.isDone()) return;
            BrowserPanel panel = null;
            JFrame frame = null;
            try {
                panel = new BrowserPanel(browser);
                frame = new JFrame(title);
                frame.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
                frame.setContentPane(panel);
                frame.pack();
                DemoScreen.place(frame);
                frame.setVisible(true);
                panel.start();
                if (!ready.complete(panel)) {
                    try { panel.close(); }
                    finally { frame.dispose(); }
                }
            } catch (RuntimeException | Error error) {
                try { if (panel != null) panel.close(); }
                catch (RuntimeException | Error cleanup) { error.addSuppressed(cleanup); }
                try { if (frame != null) frame.dispose(); }
                catch (RuntimeException | Error cleanup) { error.addSuppressed(cleanup); }
                ready.completeExceptionally(error);
            }
        });
        try { return ready.get(10, TimeUnit.SECONDS); }
        catch (Exception | Error error) {
            if (!ready.cancel(false)) {
                ready.thenAccept(panel -> SwingUtilities.invokeLater(() -> {
                    java.awt.Window window = SwingUtilities.getWindowAncestor(panel);
                    try { panel.close(); }
                    finally { if (window != null) window.dispose(); }
                }));
            }
            throw error;
        }
    }

    /**
     * Dispatches synthetic Swing mouse press and release events to exercise the panel-to-core forwarding path.
     *
     * <p>Uses an 80 ms press-to-release interval matching human click cadence.
     */
    private static void clickOnPanel(BrowserPanel panel, int x, int y) {
        SwingUtilities.invokeLater(() -> {
            panel.dispatchEvent(new MouseEvent(panel, MouseEvent.MOUSE_PRESSED,
                    System.currentTimeMillis(), 0, x, y, 1, false, MouseEvent.BUTTON1));
            Timer release = new Timer(80, event -> panel.dispatchEvent(
                    new MouseEvent(panel, MouseEvent.MOUSE_RELEASED, System.currentTimeMillis(), 0,
                            x, y, 1, false, MouseEvent.BUTTON1)));
            release.setRepeats(false);
            release.start();
        });
    }

    private static BufferedImage snapshot(BrowserPanel panel, String name) throws IOException {
        BufferedImage image = panel.snapshot();
        ImageIO.write(image, "png", OUTPUT_DIR.resolve(name).toFile());
        System.out.println("Saved snapshot " + name);
        return image;
    }

    private static boolean isBlank(BufferedImage image) {
        int first = image.getRGB(0, 0);
        for (int y = 0; y < image.getHeight(); y += 7) {
            for (int x = 0; x < image.getWidth(); x += 7) {
                if (image.getRGB(x, y) != first) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean sameImage(BufferedImage a, BufferedImage b) {
        for (int y = 0; y < a.getHeight(); y += 5) {
            for (int x = 0; x < a.getWidth(); x += 5) {
                if (a.getRGB(x, y) != b.getRGB(x, y)) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Writes a full-viewport horizontal sweep animation page for measuring frame throughput and tearing. */
    private static Path writeAnimationPage() throws IOException {
        Path page = OUTPUT_DIR.resolve("animation.html");
        Files.writeString(page, """
                <!doctype html>
                <html><head><meta charset="utf-8"><style>
                  body { margin: 0; background: #fff; overflow: hidden; }
                  .bar { position: absolute; top: 0; width: 60px; height: 100vh; background: #d00;
                         animation: sweep 2s linear infinite; }
                  @keyframes sweep { from { left: 0; } to { left: calc(100vw - 60px); } }
                </style></head><body><div class="bar"></div></body></html>
                """);
        return page;
    }

    private static void check(String what, boolean passed) {
        System.out.println((passed ? "[PASS] " : "[FAIL] ") + what);
        if (!passed) {
            failures.add(what);
        }
    }

    private static void log(Browser browser, BrowserEvent event) {
        System.out.printf("[%s] %s%n", browser.instanceId(), event);
    }
}
