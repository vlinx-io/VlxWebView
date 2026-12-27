package io.vlinx.webview.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.swing.BrowserPanel;

import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.WindowConstants;
import java.awt.event.MouseEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Diagnostic probe investigating synthetic click reliability across varying press-to-release intervals.
 *
 * <p>Repeats identical clicks across configurable press-to-release gaps and tallies navigation hits.
 * Launches the host with {@code --vlx-trace-input} enabled so timestamps are logged both when the
 * socket thread receives each event and when the UI thread forwards it to CEF.
 *
 * <pre>
 * java -cp target/classes -Dvlxwebview.host=&lt;path-to-vlxhost&gt; \
 *      io.vlinx.webview.demo.ClickProbe [rounds-per-gap] [comma-separated-gaps-ms]
 * </pre>
 *
 * <p>Opens a live window on a secondary display when available.
 *
 * <p>Pass {@code -Dvlxwebview.freshEachRound=true} to launch a fresh {@link Browser} instance per click
 * (measuring first-click reliability on a newly initialized instance).
 *
 * <p>Clicks a fixed-position link on a local test page by default. Override with
 * {@code -Dvlxwebview.probeUrl=https://example.com -Dvlxwebview.probePoint=296,207} to target a specific
 * page and point; missed clicks automatically save an annotated PNG snapshot showing the click crosshair.
 */
public final class ClickProbe {

    private static final Path OUTPUT_DIR =
            Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-clickprobe");

    /** Viewport dimensions in logical pixels; override via {@code -Dvlxwebview.probeSize=1280x800}. */
    private static int width = 900;
    private static int height = 640;
    private static final int LINK_X = 20;
    private static final int LINK_Y = 20;
    private static final int LINK_WIDTH = 200;
    private static final int LINK_HEIGHT = 60;

    private static final AtomicInteger navigations = new AtomicInteger();
    private static volatile String lastLoadStart = "";
    private static volatile String lastLoadEnd = "";

    private static Browser browser;
    private static BrowserPanel panel;
    private static String pageUrl;
    private static int clickX;
    private static int clickY;

    public static void main(String[] args) throws Exception {
        Path host = BrowserOptions.defaultHostExecutable();
        if (host == null) {
            System.err.println("Host executable not found; specify via -Dvlxwebview.host=<path>");
            System.exit(2);
        }
        int rounds = args.length > 0 ? Integer.parseInt(args[0]) : 40;
        List<Integer> gaps = new ArrayList<>();
        if (args.length > 1) {
            for (String piece : args[1].split(",")) {
                gaps.add(Integer.parseInt(piece.trim()));
            }
        } else {
            gaps.addAll(List.of(0, 16, 80));
        }

        DemoScreen.printScreens();
        Files.createDirectories(OUTPUT_DIR);
        Path first = writePages();

        pageUrl = System.getProperty("vlxwebview.probeUrl", first.toUri().toString());
        String point = System.getProperty("vlxwebview.probePoint");
        if (point != null && point.contains(",")) {
            String[] parts = point.split(",");
            clickX = Integer.parseInt(parts[0].trim());
            clickY = Integer.parseInt(parts[1].trim());
        } else {
            clickX = LINK_X + LINK_WIDTH / 2;
            clickY = LINK_Y + LINK_HEIGHT / 2;
        }
        String size = System.getProperty("vlxwebview.probeSize");
        if (size != null && size.contains("x")) {
            String[] parts = size.split("x");
            width = Integer.parseInt(parts[0].trim());
            height = Integer.parseInt(parts[1].trim());
        }
        System.out.printf("Page %s, viewport %dx%d, click point (%d,%d)%n", pageUrl, width, height, clickX, clickY);

        CompletableFuture<Void> loaded = new CompletableFuture<>();
        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(host)
                .url(pageUrl)
                .size(width, height)
                .inheritHostOutput(true)
                .traceInput(true)
                .listener(event -> {
                    if (event instanceof BrowserEvent.LoadStarted started) {
                        lastLoadStart = started.url();
                        navigations.incrementAndGet();
                    }
                    if (event instanceof BrowserEvent.LoadFinished finished) {
                        lastLoadEnd = finished.url();
                        loaded.complete(null);
                    }
                })
                .build());

        if (Boolean.getBoolean("vlxwebview.freshEachRound")) {
            browser.close();
            runFreshRounds(host, rounds, gaps);
            return;
        }

        openWindow();
        loaded.get(30, TimeUnit.SECONDS);
        Thread.sleep(2500);

        System.out.println();
        for (int gap : gaps) {
            int hit = 0;
            List<Integer> misses = new ArrayList<>();
            for (int i = 1; i <= rounds; i++) {
                goBack();
                int before = navigations.get();
                long clickedAt = System.currentTimeMillis();
                System.out.printf("[Probe] %d round %d, gap %d ms%n", clickedAt, i, gap);
                click(clickX, clickY, gap);
                boolean navigated = await(before, 2500);
                if (navigated) {
                    hit++;
                } else {
                    savePainted("miss-gap" + gap + "-round" + i + ".png");
                    boolean late = await(before, 12000);
                    misses.add(i);
                    System.out.printf("[Probe] Round %d did not navigate within 2.5 s, %s%n", i,
                            late ? "but navigated within 12 s (slow navigation, not a dropped click)"
                                 : "still did not navigate after 12 s");
                }
            }
            System.out.printf("%n===== Gap %d ms: %d/%d hits, misses: %s =====%n%n",
                    gap, hit, rounds, misses);
        }

        SwingUtilities.invokeAndWait(() -> {
            panel.close();
            var window = SwingUtilities.getWindowAncestor(panel);
            if (window != null) {
                window.dispose();
            }
        });
        browser.close();
        System.exit(0);
    }

    /** Saves what the panel actually painted along with a red crosshair at the click coordinates. */
    private static void savePainted(String name) {
        try {
            CompletableFuture<java.awt.image.BufferedImage> shot = new CompletableFuture<>();
            SwingUtilities.invokeLater(() -> {
                var image = new java.awt.image.BufferedImage(Math.max(1, panel.getWidth()),
                        Math.max(1, panel.getHeight()), java.awt.image.BufferedImage.TYPE_INT_RGB);
                var graphics = image.createGraphics();
                panel.paint(graphics);
                // Draw a red crosshair at the target click coordinates for visual inspection.
                graphics.setColor(java.awt.Color.RED);
                graphics.drawLine(clickX - 12, clickY, clickX + 12, clickY);
                graphics.drawLine(clickX, clickY - 12, clickX, clickY + 12);
                graphics.dispose();
                shot.complete(image);
            });
            javax.imageio.ImageIO.write(shot.get(10, TimeUnit.SECONDS), "png",
                    OUTPUT_DIR.resolve(name).toFile());
            System.out.println("[Probe] Saved " + name);
        } catch (Exception e) {
            System.err.println("[Probe] Failed to save snapshot: " + e);
        }
    }

    /**
     * Launches a brand-new {@link Browser} instance per round, clicks once, and closes it.
     *
     * <p>Specifically measures first-click hit rate on newly started browser instances.
     */
    private static void runFreshRounds(Path host, int rounds, List<Integer> gaps) throws Exception {
        for (int gap : gaps) {
            int hit = 0;
            List<Integer> misses = new ArrayList<>();
            for (int i = 1; i <= rounds; i++) {
                CompletableFuture<Void> loaded = new CompletableFuture<>();
                navigations.set(0);
                lastLoadStart = "";
                browser = Browser.launch(BrowserOptions.builder()
                        .hostExecutable(host)
                        .url(pageUrl)
                        .size(width, height)
                        .traceInput(true)
                        .inheritHostOutput(true)
                        .listener(event -> {
                            if (event instanceof BrowserEvent.LoadStarted started) {
                                lastLoadStart = started.url();
                                navigations.incrementAndGet();
                            }
                            if (event instanceof BrowserEvent.LoadFinished) {
                                loaded.complete(null);
                            }
                        })
                        .build());
                openWindow();
                loaded.get(30, TimeUnit.SECONDS);
                Thread.sleep(2000);

                int before = navigations.get();
                System.out.printf("[Probe] Round %d fresh instance, gap %d ms%n", i, gap);
                click(clickX, clickY, gap);
                boolean navigated = await(before, 3000);
                if (navigated) {
                    hit++;
                } else {
                    // Wait an additional 12 seconds to distinguish slow initial DNS/TLS handshake from a lost click.
                    boolean late = await(before, 12000);
                    misses.add(i);
                    System.out.printf("[Probe] Round %d first click did not navigate within 3 s, %s%n", i,
                            late ? "but navigated within 12 s (slow navigation, not a dropped click)"
                                 : "still did not navigate after 12 s");
                }

                BrowserPanel current = panel;
                SwingUtilities.invokeAndWait(() -> {
                    current.close();
                    var window = SwingUtilities.getWindowAncestor(current);
                    if (window != null) {
                        window.dispose();
                    }
                });
                browser.close();
            }
            System.out.printf("%n===== First click on fresh instance, gap %d ms: %d/%d hits, misses: %s =====%n%n",
                    gap, hit, rounds, misses);
        }
        System.exit(0);
    }

    private static boolean await(int before, long millis) throws InterruptedException {
        long deadline = System.currentTimeMillis() + millis;
        while (System.currentTimeMillis() < deadline) {
            if (navigations.get() > before && !lastLoadStart.equals(pageUrl)) {
                Thread.sleep(300);
                return true;
            }
            Thread.sleep(50);
        }
        return false;
    }

    private static void goBack() throws Exception {
        browser.navigate(pageUrl).get(5, TimeUnit.SECONDS);
        Thread.sleep(700);
    }

    /** Dispatches press and release separated by {@code gap} ms (or back-to-back when {@code gap <= 0}). */
    private static void click(int x, int y, int gap) {
        SwingUtilities.invokeLater(() -> {
            panel.dispatchEvent(new MouseEvent(panel, MouseEvent.MOUSE_PRESSED,
                    System.currentTimeMillis(), 0, x, y, 1, false, MouseEvent.BUTTON1));
            if (gap <= 0) {
                panel.dispatchEvent(new MouseEvent(panel, MouseEvent.MOUSE_RELEASED,
                        System.currentTimeMillis(), 0, x, y, 1, false, MouseEvent.BUTTON1));
                return;
            }
            Timer release = new Timer(gap, event -> panel.dispatchEvent(
                    new MouseEvent(panel, MouseEvent.MOUSE_RELEASED, System.currentTimeMillis(), 0,
                            x, y, 1, false, MouseEvent.BUTTON1)));
            release.setRepeats(false);
            release.start();
        });
    }

    private static void openWindow() throws Exception {
        CompletableFuture<Void> ready = new CompletableFuture<>();
        SwingUtilities.invokeLater(() -> {
            panel = new BrowserPanel(browser);
            JFrame frame = new JFrame("Click Probe");
            frame.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
            frame.setContentPane(panel);
            frame.pack();
            DemoScreen.place(frame);
            frame.setVisible(true);
            panel.start();
            ready.complete(null);
        });
        ready.get(10, TimeUnit.SECONDS);
    }

    private static Path writePages() throws Exception {
        String style = "<style>#target{position:absolute;left:20px;top:20px;width:200px;height:60px;"
                + "background:#1a5fb4;color:#fff;display:block;text-align:center;line-height:60px;"
                + "text-decoration:none;font:18px sans-serif}</style>";
        Path first = OUTPUT_DIR.resolve("first.html");
        Files.writeString(first, "<!doctype html><meta charset=\"utf-8\"><title>first</title>"
                + style + "<a id=\"target\" href=\"second.html\">Click to navigate</a>");
        Files.writeString(OUTPUT_DIR.resolve("second.html"),
                "<!doctype html><meta charset=\"utf-8\"><title>second</title>"
                        + "<body style=\"background:#0b6e4f\">");
        return first;
    }
}
