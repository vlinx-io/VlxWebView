package io.vlinx.webview.swing.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.swing.BrowserPanel;

import javax.swing.SwingUtilities;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/**
 * Scoped integration regression for headless Swing with a real off-screen Browser.
 * Uses public AWT events without creating windows, native drop targets, or OS-level input.
 */
public final class HeadlessPanelAcceptance {
    private static final List<String> failures = new ArrayList<>();
    private static int checks;

    private HeadlessPanelAcceptance() { }

    public static void main(String[] args) throws Exception {
        Browser browser = null;
        BrowserPanel panel = null;
        try {
            check("Running in headless mode", GraphicsEnvironment.isHeadless());
            if (!GraphicsEnvironment.isHeadless()) {
                throw new IllegalStateException("This regression test requires -Djava.awt.headless=true");
            }
            Path directory = Path.of(System.getProperty("user.home"), "headless-swing-panel");
            Files.createDirectories(directory);
            Path page = directory.resolve("page.html");
            Files.writeString(page, """
                    <!doctype html><meta charset="utf-8">
                    <style>body{margin:0;background:#123456}button{position:absolute;
                    left:20px;top:20px;width:150px;height:60px}</style>
                    <button onclick="document.body.dataset.clicked='yes'">Headless</button>
                    """);
            CompletableFuture<Void> loaded = new CompletableFuture<>();
            browser = Browser.launch(BrowserOptions.builder()
                    .hostExecutable(BrowserOptions.defaultHostExecutable())
                    .url(page.toUri().toString()).size(320, 180).deviceScaleFactor(1)
                    .listener(event -> {
                        if (event instanceof BrowserEvent.LoadFinished) loaded.complete(null);
                    }).build());
            loaded.get(20, TimeUnit.SECONDS);
            Browser actualBrowser = browser;
            panel = onEdt(() -> {
                BrowserPanel created = new BrowserPanel(actualBrowser);
                created.setSize(320, 180);
                created.start();
                return created;
            });
            BrowserPanel actualPanel = panel;
            actualPanel.defaultHandlersReady().get(5, TimeUnit.SECONDS);
            check("Headless component initializes without a native DropTarget",
                    onEdt(() -> actualPanel.getDropTarget() == null));
            boolean hasFrame = await(() -> onEdt(() -> actualPanel.framesDisplayed() > 0));
            check("Headless component reads real Browser frames", hasFrame);
            BufferedImage rendered = onEdt(() -> {
                BufferedImage image = new BufferedImage(320, 180, BufferedImage.TYPE_INT_ARGB);
                Graphics2D graphics = image.createGraphics();
                try { actualPanel.paint(graphics); }
                finally { graphics.dispose(); }
                return image;
            });
            try {
                check("Off-screen paint preserves page background color", (rendered.getRGB(250, 100) & 0xffffff) == 0x123456);
            } finally { rendered.flush(); }
            browser.setFocus(true).get(5, TimeUnit.SECONDS);
            onEdt(() -> {
                long now = System.currentTimeMillis();
                actualPanel.dispatchEvent(new MouseEvent(actualPanel, MouseEvent.MOUSE_PRESSED,
                        now, InputEvent.BUTTON1_DOWN_MASK, 60, 40, 1, false, MouseEvent.BUTTON1));
                actualPanel.dispatchEvent(new MouseEvent(actualPanel, MouseEvent.MOUSE_RELEASED,
                        now + 1, 0, 60, 40, 1, false, MouseEvent.BUTTON1));
                return null;
            });
            check("Public AWT mouse events reach the real page through the component", await(() ->
                    "yes".equals(actualBrowser.executeJavaScript("document.body.dataset.clicked").get(3, TimeUnit.SECONDS))));
            onEdt(() -> { actualPanel.close(); actualPanel.close(); return null; });
            check("Closing the component does not close the caller's Browser", browser.isAlive());
            boolean rejected = onEdt(() -> {
                try { actualPanel.start(); return false; }
                catch (IllegalStateException expected) { return true; }
            });
            check("Closed component rejects restart", rejected);
        } catch (Throwable error) {
            error.printStackTrace();
            failures.add("Integration regression exception: " + error);
        } finally {
            if (panel != null) {
                BrowserPanel remainingPanel = panel;
                try { onEdt(() -> { remainingPanel.close(); return null; }); }
                catch (Throwable error) { error.printStackTrace(); failures.add("Component cleanup failed: " + error); }
            }
            if (browser != null) {
                try { browser.close(); }
                catch (Throwable error) { error.printStackTrace(); failures.add("Browser cleanup failed: " + error); }
            }
        }
        System.out.println("CHECKS=" + checks + " FAILURES=" + failures.size());
        failures.forEach(failure -> System.err.println("[FAIL] " + failure));
        System.exit(failures.isEmpty() ? 0 : 1);
    }

    private static boolean await(Callable<Boolean> condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        do {
            if (condition.call()) return true;
            Thread.sleep(25);
        } while (System.nanoTime() < deadline);
        return false;
    }

    private static <T> T onEdt(Callable<T> action) throws Exception {
        if (SwingUtilities.isEventDispatchThread()) return action.call();
        FutureTask<T> task = new FutureTask<>(action);
        SwingUtilities.invokeLater(task);
        return task.get(5, TimeUnit.SECONDS);
    }

    private static void check(String description, boolean passed) {
        checks++;
        System.out.println((passed ? "[PASS] " : "[FAIL] ") + description);
        if (!passed) failures.add(description);
    }
}
