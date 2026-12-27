package io.vlinx.webview.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.swing.BrowserPanel;

import javax.imageio.ImageIO;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.WindowConstants;
import java.awt.Dimension;
import java.awt.GraphicsConfiguration;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Acceptance suite for viewport resizing, display scaling, and HiDPI rendering.
 *
 * <pre>
 * java -cp target/classes -Dvlxwebview.host=&lt;path-to-vlxhost&gt; \
 *      io.vlinx.webview.demo.ResizeAcceptance
 * </pre>
 *
 * <p>Check 4 (dynamic display scale switching) requires two system properties:
 * {@code -Dvlxwebview.scaleTool=<path-to-vlxscale>} and {@code -Dvlxwebview.scaleDisplay=<display-id>}.
 * When provided, the runner records the display's current mode, switches to 1x scaling, verifies
 * renegotiation, and restores the original mode (including via a JVM shutdown hook if interrupted).
 *
 * <p>The test window opens on a secondary display by default; when running check 4,
 * {@code -Dvlxwebview.scaleDisplay} must target that same display so the window receives the scale
 * change notification.
 *
 * <p>Captured images are saved under {@code ~/Temp/vlx-webview-resize/}. Exits with code 0 when all
 * checks pass.
 */
public final class ResizeAcceptance {

    private static final Path OUTPUT_DIR =
            Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-resize");

    private static final int START_WIDTH = 900;
    private static final int START_HEIGHT = 640;

    /** Logical pixel bounds of the test link, pinned to the top-left regardless of viewport size. */
    private static final int LINK_X = 20;
    private static final int LINK_Y = 20;
    private static final int LINK_WIDTH = 200;
    private static final int LINK_HEIGHT = 60;

    private static final List<String> failures = new ArrayList<>();

    private static Browser browser;
    private static BrowserPanel panel;
    private static JFrame frame;
    private static final AtomicReference<String> lastLoadStart = new AtomicReference<>("");
    private static final AtomicInteger navigations = new AtomicInteger();

    /** Display scale switching configuration: tool path, target display ID, and original mode ID. */
    private static String scaleTool;
    private static String scaleDisplay;
    private static String originalDisplayMode;

    private static final int TOOL_OUTPUT_LIMIT = 1024 * 1024;
    private static final int TOOL_PROCESS_LIMIT = 256;

    public static void main(String[] args) throws Exception {
        Path host = BrowserOptions.defaultHostExecutable();
        if (host == null) {
            System.err.println("Host executable not found; specify via -Dvlxwebview.host=<path>");
            System.exit(2);
        }
        DemoScreen.printScreens();
        Files.createDirectories(OUTPUT_DIR);
        Path start = writePages();

        CompletableFuture<Void> loaded = new CompletableFuture<>();
        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(host)
                .url(start.toUri().toString())
                .size(START_WIDTH, START_HEIGHT)
                .listener(event -> {
                    if (event instanceof BrowserEvent.LoadFinished) {
                        loaded.complete(null);
                    }
                    if (event instanceof BrowserEvent.LoadStarted started) {
                        lastLoadStart.set(started.url());
                        navigations.incrementAndGet();
                    }
                })
                .build());

        openWindow();
        loaded.get(30, TimeUnit.SECONDS);
        // Once shown, BrowserPanel immediately negotiates the display's native scale factor; wait for it to settle.
        Thread.sleep(2000);

        double screenScale = onEdt(() -> {
            GraphicsConfiguration configuration = panel.getGraphicsConfiguration();
            return configuration.getDefaultTransform().getScaleX();
        });
        System.out.printf("Current display scale factor: %.2fx%n%n", screenScale);

        checkTwo_hiDpi(screenScale);
        checkOne_continuousResize();
        checkThree_clickAfterResize();
        checkFour_scaleSwitch();
        checkFive_memory();

        onEdt(() -> {
            panel.close();
            frame.dispose();
            return null;
        });
        browser.close();

        System.out.println();
        if (failures.isEmpty()) {
            System.out.println("All acceptance checks passed; images saved in " + OUTPUT_DIR);
            System.exit(0);
        }
        failures.forEach(failure -> System.out.println("[FAIL] " + failure));
        System.exit(1);
    }

    // ---------------------------------------------------------------- Check 2: HiDPI

    private static void checkTwo_hiDpi(double screenScale) throws Exception {
        int logicalWidth = browser.frameBuffer().logicalWidth();
        int physicalWidth = browser.frameBuffer().width();
        System.out.printf("Frame: logical %dx%d, physical %dx%d, scale %.2fx%n",
                logicalWidth, browser.frameBuffer().logicalHeight(),
                physicalWidth, browser.frameBuffer().height(), browser.frameBuffer().scaleFactor());

        check("Host renders frames at the display's native scale factor",
                Math.abs(browser.frameBuffer().scaleFactor() - screenScale) < 0.001);
        check("Physical pixel width equals logical width times scale factor",
                physicalWidth == (int) Math.round(logicalWidth * screenScale));

        savePainted("sharpness-window-painted.png");
        BufferedImage retina = save(panel.snapshot(), "sharpness-native-scale.png");
        double sharpAtScale = edgeEnergy(retina);

        // Quantify text sharpness objectively via horizontal neighbor luminance differences per pixel.
        // Both renders are compared at the same physical resolution: native HiDPI rendering produces
        // crisp glyph edges, whereas upscaling a 1x render blurs transitions and lowers edge energy.
        int logicalW = browser.frameBuffer().logicalWidth();
        int logicalH = browser.frameBuffer().logicalHeight();
        browser.resize(logicalW, logicalH, 1.0).get(10, TimeUnit.SECONDS);
        Thread.sleep(1500);
        BufferedImage plain = panel.snapshot();
        BufferedImage stretched = save(scaleTo(plain, retina.getWidth(), retina.getHeight()),
                "sharpness-1x-stretched.png");
        double sharpStretched = edgeEnergy(stretched);
        System.out.printf("At %dx%d physical pixels: native edge energy %.1f vs upscaled 1x %.1f%n",
                retina.getWidth(), retina.getHeight(), sharpAtScale, sharpStretched);
        if (screenScale > 1.0) {
            check("Native HiDPI rendering retains significantly more detail than upscaled 1x rendering",
                    sharpAtScale > sharpStretched * 1.3);
        }

        // Restore native scale explicitly because BrowserPanel still considers its last negotiated
        // scale current after our manual browser.resize(..., 1.0) override.
        browser.resize(logicalW, logicalH, screenScale).get(10, TimeUnit.SECONDS);
        Thread.sleep(1500);
        check("Restoring native scale factor resumes physical-pixel rendering",
                Math.abs(browser.frameBuffer().scaleFactor() - screenScale) < 0.001);
    }

    // ---------------------------------------------------------------- Check 1: Continuous Resize

    private static void checkOne_continuousResize() throws Exception {
        System.out.println();
        System.out.println("Continuously resizing window to simulate border dragging...");
        long negotiationsBefore = panel.resizeNegotiations();
        AtomicInteger blankSamples = new AtomicInteger();
        AtomicInteger samples = new AtomicInteger();

        // Sample the painted output every 20 ms during continuous resizing to detect white flashes.
        Timer sampler = new Timer(20, event -> {
            BufferedImage painted = paintToImage();
            samples.incrementAndGet();
            if (isBlank(painted)) {
                blankSamples.incrementAndGet();
            }
        });
        onEdt(() -> {
            sampler.start();
            return null;
        });

        int steps = 60;
        for (int i = 0; i < steps; i++) {
            int width = 700 + (i * 13) % 500;
            int height = 500 + (i * 7) % 320;
            setWindowSize(width, height);
            Thread.sleep(25);        // Shorter than the 100 ms debounce window to simulate live dragging
        }
        setWindowSize(1024, 700);
        Thread.sleep(2500);
        onEdt(() -> {
            sampler.stop();
            return null;
        });

        long negotiations = panel.resizeNegotiations() - negotiationsBefore;
        System.out.printf("%d size changes, %d host negotiations; %d frames sampled, %d blank%n",
                steps, negotiations, samples.get(), blankSamples.get());

        check("Resize debounce active: negotiations far fewer than size changes", negotiations < steps / 2);
        check("No blank flashes during continuous resize (zero uniform-color samples)", blankSamples.get() == 0);
        check("Host process survived continuous resize", browser.isAlive());

        int panelWidth = onEdt(panel::getWidth);
        int panelHeight = onEdt(panel::getHeight);
        check("Final frame logical dimensions match panel size",
                browser.frameBuffer().logicalWidth() == panelWidth
                        && browser.frameBuffer().logicalHeight() == panelHeight);
        System.out.printf("Panel %dx%d, frame %dx%d (logical)%n", panelWidth, panelHeight,
                browser.frameBuffer().logicalWidth(), browser.frameBuffer().logicalHeight());
        savePainted("after-continuous-resize.png");
    }

    // ---------------------------------------------------------------- Check 3: Click Accuracy After Resize

    private static void checkThree_clickAfterResize() throws Exception {
        System.out.println();
        setWindowSize(1180, 760);
        Thread.sleep(2000);
        check("Clicking link center triggers navigation",
                clickNavigates(LINK_X + LINK_WIDTH / 2, LINK_Y + LINK_HEIGHT / 2));

        goBackToStart();
        // One pixel inside the bottom-right corner of the link should still hit.
        check("Clicking link edge (1 px inside bottom-right corner) triggers navigation",
                clickNavigates(LINK_X + LINK_WIDTH - 1, LINK_Y + LINK_HEIGHT - 1));

        goBackToStart();
        check("Clicking outside link (2 px past bottom-right corner) does not navigate",
                !clickNavigates(LINK_X + LINK_WIDTH + 2, LINK_Y + LINK_HEIGHT + 2));
        savePainted("click-after-resize.png");
    }

    // ---------------------------------------------------------------- Check 4: Display Scale Switch

    private static void checkFour_scaleSwitch() throws Exception {
        System.out.println();
        scaleTool = System.getProperty("vlxwebview.scaleTool");
        scaleDisplay = System.getProperty("vlxwebview.scaleDisplay");
        if (scaleTool == null || scaleTool.isBlank() || scaleDisplay == null || scaleDisplay.isBlank()) {
            System.out.println("Skipping check 4: specify -Dvlxwebview.scaleTool and -Dvlxwebview.scaleDisplay");
            failures.add("Check 4 skipped: display scale switching tool not configured");
            return;
        }

        originalDisplayMode = runTool("current", scaleDisplay).trim();
        // Ensure the display mode is restored even if the process exits abnormally.
        Runtime.getRuntime().addShutdownHook(new Thread(ResizeAcceptance::restoreDisplayMode));
        String oneToOne = runTool("find", scaleDisplay, "1").trim();
        System.out.println("Display " + scaleDisplay + " original mode " + originalDisplayMode
                + ", 1x mode " + oneToOne);

        double before = browser.frameBuffer().scaleFactor();
        runTool("set", scaleDisplay, oneToOne);
        double screenAfter = awaitScreenScaleChange(before);
        double after = browser.frameBuffer().scaleFactor();
        System.out.printf("Display scale switch: %.2fx -> OS reports %.2fx, host renders at %.2fx%n",
                before, screenAfter, after);

        check("Host renegotiates scale factor after display scale change",
                Math.abs(after - screenAfter) < 0.001 && Math.abs(after - before) > 0.001);
        check("Physical pixel width matches logical width at new scale factor",
                browser.frameBuffer().width()
                        == (int) Math.round(browser.frameBuffer().logicalWidth() * after));
        goBackToStart();
        check("Mouse clicks remain accurate after scale switch",
                clickNavigates(LINK_X + LINK_WIDTH / 2, LINK_Y + LINK_HEIGHT / 2));
        savePainted("after-scale-switch.png");

        restoreDisplayMode();
        awaitScreenScaleChange(screenAfter);
        Thread.sleep(1500);
        System.out.printf("Restored original mode: host renders at %.2fx%n", browser.frameBuffer().scaleFactor());
        check("Host readapts when restored to original display scale factor",
                Math.abs(browser.frameBuffer().scaleFactor() - before) < 0.001);
    }

    /** Waits until Swing reports a display scale factor different from {@code previous} and returns it. */
    private static double awaitScreenScaleChange(double previous) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        double current = previous;
        while (System.nanoTime() < deadline) {
            current = onEdt(() -> {
                GraphicsConfiguration configuration = panel.getGraphicsConfiguration();
                return configuration == null ? -1.0
                        : configuration.getDefaultTransform().getScaleX();
            });
            if (Math.abs(current - previous) > 0.001) {
                // Allow debounce expiry, shared-memory recreation, and first frame delivery.
                Thread.sleep(2500);
                return current;
            }
            Thread.sleep(100);
        }
        return current;
    }

    private static void restoreDisplayMode() {
        if (originalDisplayMode == null) {
            return;
        }
        try {
            runTool("set", scaleDisplay, originalDisplayMode);
        } catch (Exception e) {
            System.err.println("Failed to restore display mode; run manually: " + scaleTool + " set "
                    + scaleDisplay + " " + originalDisplayMode);
        }
    }

    private static String runTool(String... arguments) throws Exception {
        List<String> command = new ArrayList<>();
        command.add(scaleTool);
        command.addAll(List.of(arguments));
        // Redirect output to a regular file to avoid pipe backpressure and lingering reader threads on timeout.
        Path outputFile = Files.createTempFile("vlx-webview-scale-", ".log");
        Process process = null;
        Map<Long, ProcessHandle> owned = new LinkedHashMap<>();
        Exception failure = null;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        try {
            process = new ProcessBuilder(command).redirectErrorStream(true)
                    .redirectOutput(outputFile.toFile()).start();
            owned.put(process.pid(), process.toHandle());
            process.getOutputStream().close();
            while (true) {
                if (Thread.interrupted()) {
                    throw new InterruptedException("Display scale tool execution interrupted");
                }
                rememberToolChildren(owned);
                if (Files.size(outputFile) > TOOL_OUTPUT_LIMIT) {
                    throw new IOException("Display scale tool output exceeded 1 MiB (root PID "
                            + process.pid() + ")");
                }
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    throw new IOException("Display scale tool timed out (30 s, root PID "
                            + process.pid() + ")");
                }
                if (!process.isAlive() && (process.exitValue() != 0
                        || owned.values().stream().noneMatch(ProcessHandle::isAlive))) {
                    break;
                }
                long pause = Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(10));
                if (process.isAlive()) {
                    process.waitFor(pause, TimeUnit.NANOSECONDS);
                } else {
                    TimeUnit.NANOSECONDS.sleep(pause);
                }
            }
            byte[] bytes;
            try (var input = Files.newInputStream(outputFile)) {
                bytes = input.readNBytes(TOOL_OUTPUT_LIMIT + 1);
            }
            if (bytes.length > TOOL_OUTPUT_LIMIT) {
                throw new IOException("Display scale tool output exceeded 1 MiB");
            }
            if (Thread.interrupted()) {
                throw new InterruptedException("Display scale tool execution interrupted");
            }
            if (System.nanoTime() - deadline >= 0) {
                throw new IOException("Display scale tool timed out (30 s, root PID "
                        + process.pid() + ")");
            }
            String output = new String(bytes);
            if (process.exitValue() != 0) {
                String detail = output.length() <= 2000 ? output : output.substring(0, 2000) + "...";
                throw new IOException("Display scale tool failed: " + detail);
            }
            return output;
        } catch (Exception e) {
            failure = e;
            throw e;
        } finally {
            IOException cleanupFailure = cleanupTool(process, owned, outputFile);
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            if (cleanupFailure != null) {
                if (failure != null) {
                    failure.addSuppressed(cleanupFailure);
                } else {
                    throw cleanupFailure;
                }
            }
        }
    }

    private static void rememberToolChildren(Map<Long, ProcessHandle> owned) throws IOException {
        // Retain verified ProcessHandles as observed to avoid killing recycled PIDs later.
        for (ProcessHandle parent : List.copyOf(owned.values())) {
            try (var children = parent.descendants()) {
                var iterator = children.iterator();
                while (iterator.hasNext()) {
                    ProcessHandle child = iterator.next();
                    if (!owned.containsKey(child.pid())) {
                        owned.put(child.pid(), child);
                        if (owned.size() > TOOL_PROCESS_LIMIT) {
                            throw new IOException("Display scale tool spawned more than 256 processes");
                        }
                    }
                }
            }
        }
    }

    private static IOException cleanupTool(Process process, Map<Long, ProcessHandle> owned,
                                            Path outputFile) {
        boolean interrupted = Thread.interrupted();
        IOException failure = null;
        try {
            // Only terminate handles confirmed during this invocation; kill root first to stop further spawning.
            if (process != null) {
                process.destroyForcibly();
            }
            for (ProcessHandle handle : owned.values()) {
                if (handle.isAlive()) {
                    handle.destroyForcibly();
                }
            }
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (owned.values().stream().anyMatch(ProcessHandle::isAlive)
                    && System.nanoTime() - deadline < 0) {
                try {
                    Thread.sleep(10);
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
            List<Long> survivors = owned.values().stream().filter(ProcessHandle::isAlive)
                    .map(ProcessHandle::pid).toList();
            if (!survivors.isEmpty()) {
                failure = new IOException("Tool process cleanup did not finish within 2 s; surviving PIDs: " + survivors);
            }
            if (process != null) {
                process.getInputStream().close();
                process.getErrorStream().close();
                process.getOutputStream().close();
            }
        } catch (Exception e) {
            failure = new IOException("Failed to clean up tool process or streams", e);
        } finally {
            try {
                Files.deleteIfExists(outputFile);
            } catch (IOException e) {
                if (failure == null) {
                    failure = new IOException("Failed to delete temporary tool output file", e);
                } else {
                    failure.addSuppressed(e);
                }
            }
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        return failure;
    }

    // ---------------------------------------------------------------- Check 5: Memory & Shared-Memory Files

    private static void checkFive_memory() throws Exception {
        System.out.println();
        System.out.println("Resizing continuously for 30 s to inspect RSS, heap, and shared-memory files...");
        long pid = browser.hostProcessId();
        long rssBefore = residentKilobytes(pid);
        long heapBefore = usedHeapBytes();

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        int step = 0;
        while (System.nanoTime() < deadline) {
            setWindowSize(760 + (step * 37) % 460, 520 + (step * 23) % 300);
            Thread.sleep(120);       // Slightly exceeds debounce so every step recreates shared memory
            step++;
        }
        setWindowSize(1024, 700);
        Thread.sleep(2000);

        long rssAfter = residentKilobytes(pid);
        long heapAfter = usedHeapBytes();
        long shmBeforeGc = countShmFiles();
        // On Windows, unlinked shared-memory files remain visible in the directory until Java's
        // MappedByteBuffer / Arena mapping is reclaimed; request GC before checking for leaked handles.
        System.gc();
        Thread.sleep(2000);
        long shmFiles = countShmFiles();

        System.out.printf("%d recreations; host RSS %d KB -> %d KB (%+d KB), "
                        + "JVM heap %.1f MB -> %.1f MB; %d .shm file(s) remaining (%d before GC)%n",
                step, rssBefore, rssAfter, rssAfter - rssBefore,
                heapBefore / 1048576.0, heapAfter / 1048576.0, shmFiles, shmBeforeGc);

        check("Host RSS remained bounded over 30 s (< 120 MB growth)",
                rssAfter - rssBefore < 120 * 1024);
        check("Old shared-memory files cleaned up; only active region remains", shmFiles == 1);
        check("Host remained alive after 30 s resize stress", browser.isAlive());
    }

    private static long countShmFiles() throws IOException {
        try (var files = Files.list(browser.instanceDirectory())) {
            return files.filter(path -> path.getFileName().toString().endsWith(".shm")).count();
        }
    }

    private static long residentKilobytes(long pid) throws IOException, InterruptedException {
        if (System.getProperty("os.name", "").toLowerCase().contains("win")) {
            // Windows uses tasklist CSV output where the last column is the working set (e.g., "12,345 K").
            Process process = new ProcessBuilder("tasklist", "/FI", "PID eq " + pid, "/FO", "CSV",
                    "/NH").redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes()).trim();
            process.waitFor();
            int lastQuote = output.lastIndexOf('"');
            int openQuote = lastQuote > 0 ? output.lastIndexOf('"', lastQuote - 1) : -1;
            if (openQuote < 0) {
                return -1;
            }
            String digits = output.substring(openQuote + 1, lastQuote).replaceAll("[^0-9]", "");
            return digits.isEmpty() ? -1 : Long.parseLong(digits);
        }
        Process process = new ProcessBuilder("ps", "-o", "rss=", "-p", String.valueOf(pid))
                .redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes()).trim();
        process.waitFor();
        return output.isEmpty() ? -1 : Long.parseLong(output);
    }

    private static long usedHeapBytes() {
        Runtime runtime = Runtime.getRuntime();
        System.gc();
        return runtime.totalMemory() - runtime.freeMemory();
    }

    // ---------------------------------------------------------------- Helpers

    private static void openWindow() throws Exception {
        onEdt(() -> {
            panel = new BrowserPanel(browser);
            frame = new JFrame("VlxWebView Resize Acceptance");
            frame.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
            frame.setContentPane(panel);
            frame.pack();
            DemoScreen.place(frame);
            frame.setVisible(true);
            panel.start();
            return null;
        });
    }

    private static void setWindowSize(int width, int height) throws Exception {
        onEdt(() -> {
            panel.setPreferredSize(new Dimension(width, height));
            frame.pack();
            return null;
        });
    }

    /** Bilinearly scales {@code source} to {@code width}x{@code height} to compare 1x upscaling against native HiDPI. */
    private static BufferedImage scaleTo(BufferedImage source, int width, int height) {
        BufferedImage target = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var graphics = target.createGraphics();
        graphics.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,
                java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        graphics.drawImage(source, 0, 0, width, height, null);
        graphics.dispose();
        return target;
    }

    /**
     * Synthesizes a click at {@code (x, y)} and waits up to 5 seconds to observe whether navigation starts.
     */
    private static boolean clickNavigates(int x, int y) throws Exception {
        int before = navigations.get();
        clickOnPanel(x, y);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            if (navigations.get() > before && lastLoadStart.get().contains("second")) {
                Thread.sleep(500);
                return true;
            }
            Thread.sleep(50);
        }
        return false;
    }

    private static void goBackToStart() throws Exception {
        browser.navigate(OUTPUT_DIR.resolve("first.html").toUri().toString()).get(5, TimeUnit.SECONDS);
        Thread.sleep(1200);
    }

    /**
     * Dispatches synthetic mouse press and release events directly onto {@code panel}, exercising
     * the same Swing listener and coordinate-mapping path as physical user clicks.
     */
    private static void clickOnPanel(int x, int y) {
        SwingUtilities.invokeLater(() -> {
            panel.dispatchEvent(new MouseEvent(panel, MouseEvent.MOUSE_PRESSED,
                    System.currentTimeMillis(), 0, x, y, 1, false, MouseEvent.BUTTON1));
            panel.dispatchEvent(new MouseEvent(panel, MouseEvent.MOUSE_RELEASED,
                    System.currentTimeMillis(), 0, x, y, 1, false, MouseEvent.BUTTON1));
        });
    }

    /** Captures what {@code panel} paints at logical pixel resolution. */
    private static BufferedImage paintToImage() {
        int width = Math.max(1, panel.getWidth());
        int height = Math.max(1, panel.getHeight());
        BufferedImage shot = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var graphics = shot.createGraphics();
        panel.paint(graphics);
        graphics.dispose();
        return shot;
    }

    private static BufferedImage savePainted(String name) throws Exception {
        BufferedImage shot = onEdt(ResizeAcceptance::paintToImage);
        return save(shot, name);
    }

    private static BufferedImage save(BufferedImage image, String name) throws IOException {
        ImageIO.write(image, "png", OUTPUT_DIR.resolve(name).toFile());
        System.out.println("Saved " + name);
        return image;
    }

    /** Mean absolute luminance difference between horizontally adjacent pixels (x100); higher indicates sharper edges. */
    private static double edgeEnergy(BufferedImage image) {
        long total = 0;
        long count = 0;
        for (int y = 0; y < image.getHeight(); y++) {
            int previous = luminance(image.getRGB(0, y));
            for (int x = 1; x < image.getWidth(); x++) {
                int current = luminance(image.getRGB(x, y));
                total += Math.abs(current - previous);
                previous = current;
                count++;
            }
        }
        return count == 0 ? 0 : (double) total / count * 100;
    }

    private static int luminance(int rgb) {
        return (((rgb >> 16) & 0xFF) * 299 + ((rgb >> 8) & 0xFF) * 587 + (rgb & 0xFF) * 114) / 1000;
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

    private static <T> T onEdt(java.util.concurrent.Callable<T> action) throws Exception {
        CompletableFuture<T> result = new CompletableFuture<>();
        SwingUtilities.invokeLater(() -> {
            try {
                result.complete(action.call());
            } catch (Exception e) {
                result.completeExceptionally(e);
            }
        });
        // Allow a generous timeout because repeated multi-megabyte buffer allocations during
        // continuous resize stress can trigger GC pauses on the EDT.
        return result.get(60, TimeUnit.SECONDS);
    }

    /**
     * Writes two local HTML pages: {@code first.html} pins a target link at fixed top-left logical
     * coordinates and fills the body with fine text for HiDPI sharpness sampling.
     */
    private static Path writePages() throws IOException {
        String style = """
                <style>
                  body { margin: 0; background: #fff; font: 13px/1.5 -apple-system, sans-serif; color: #222; }
                  #target { position: absolute; left: 20px; top: 20px; width: 200px; height: 60px;
                            background: #1a5fb4; color: #fff; display: block; text-align: center;
                            line-height: 60px; text-decoration: none; font-size: 18px; }
                  .text { padding: 100px 16px 16px; column-count: 3; column-gap: 24px; }
                </style>
                """;
        String filler = ("Sharpness sample text 0123456789 ").repeat(120);
        Path first = OUTPUT_DIR.resolve("first.html");
        Files.writeString(first, "<!doctype html><meta charset=\"utf-8\"><title>first</title>"
                + style + "<a id=\"target\" href=\"second.html\">Click to navigate</a>"
                + "<div class=\"text\">" + filler + "</div>");
        Files.writeString(OUTPUT_DIR.resolve("second.html"),
                "<!doctype html><meta charset=\"utf-8\"><title>second</title>"
                        + "<body style=\"background:#0b6e4f;color:#fff;font:24px sans-serif\">"
                        + "<p>Second page: click hit the target.</p>");
        return first;
    }

    private static void check(String what, boolean passed) {
        System.out.println((passed ? "[PASS] " : "[FAIL] ") + what);
        if (!passed) {
            failures.add(what);
        }
    }
}
