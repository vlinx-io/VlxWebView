package io.vlinx.webview.swt.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.demo.FrameChecks;
import io.vlinx.webview.demo.UiTestPage;
import io.vlinx.webview.swt.BrowserCanvas;

import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Shell;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * End-to-end off-screen SWT acceptance suite covering rendering, mouse navigation and scrolling,
 * keyboard input, and window resizing / HiDPI scaling.
 *
 * <pre>
 * java -XstartOnFirstThread -Djava.awt.headless=true \
 *      -cp &lt;core&gt;:&lt;swt-module&gt;:&lt;swt-jar&gt; \
 *      -Dvlxwebview.host=&lt;path-to-vlxhost&gt; \
 *      io.vlinx.webview.swt.demo.SwtAcceptance
 * </pre>
 *
 * <p><b>{@code -XstartOnFirstThread} is required on macOS</b> because SWT requires the UI event
 * loop to run on thread 0. {@code -Djava.awt.headless=true} ensures that saving verification PNGs
 * via {@code BufferedImage} never initializes the AWT windowing toolkit.
 *
 * <p>Opens on a secondary monitor when available and writes frame snapshots under
 * {@code ~/Temp/vlx-webview-swt-acceptance/}. Exits with 0 when all checks pass, or 1 on failure.
 *
 * <p>Mouse and keyboard checks dispatch synthetic SWT events ({@code notifyListeners}) rather than
 * OS-level accessibility injection so tests run unattended without macOS Accessibility prompts,
 * verifying end-to-end event forwarding against actual DOM/page state.
 */
public final class SwtAcceptance {

    private static final Path OUTPUT_DIR =
            Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-swt-acceptance");
    private static final int WIDTH = 900;
    private static final int HEIGHT = 640;

    private static final List<String> failures = new ArrayList<>();
    private static int checks;

    private static Display display;
    private static Shell shell;
    private static BrowserCanvas canvas;
    private static Browser browser;

    private SwtAcceptance() {
    }

    public static void main(String[] args) throws Exception {
        Path host = BrowserOptions.defaultHostExecutable();
        if (host == null) {
            System.err.println("Host executable not found; specify via -Dvlxwebview.host=<path>");
            System.exit(2);
        }
        Path page = UiTestPage.write(OUTPUT_DIR);

        display = new Display();
        double scale = SwtScreen.secondary(display).getZoom() / 100.0;

        CompletableFuture<Void> loaded = new CompletableFuture<>();
        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(host)
                .url(page.toUri().toString())
                .size(WIDTH, HEIGHT)
                .deviceScaleFactor(scale)
                .listener(event -> {
                    if (event instanceof BrowserEvent.LoadFinished) {
                        loaded.complete(null);
                    }
                })
                .build());

        shell = new Shell(display);
        shell.setText("VlxWebView SWT Acceptance");
        shell.setLayout(new FillLayout());
        canvas = new BrowserCanvas(shell, browser);
        SwtScreen.place(shell, WIDTH, HEIGHT);
        shell.open();
        canvas.setFocus();
        canvas.start();

        AtomicInteger exitCode = new AtomicInteger();
        AtomicBoolean finished = new AtomicBoolean();
        Thread worker = new Thread(() -> {
            try {
                loaded.get(30, TimeUnit.SECONDS);
                runChecks();
            } catch (Throwable t) {
                t.printStackTrace();
                failures.add("Acceptance execution threw an exception: " + t);
            }
            try {
                display.syncExec(() -> { if (!canvas.isDisposed()) canvas.dispose(); });
            } catch (Exception error) {
                error.printStackTrace();
                failures.add("Failed to dispose SWT widget: " + error);
            } finally {
                try { browser.close(); }
                catch (Exception error) {
                    error.printStackTrace();
                    failures.add("Failed to close Browser: " + error);
                }
            }
            System.out.println();
            if (failures.isEmpty()) {
                System.out.println("All checks passed");
            } else {
                System.out.println("Failed checks (" + failures.size() + "):");
                failures.forEach(f -> System.out.println("  " + f));
                exitCode.set(1);
            }
            System.out.println("CHECKS=" + checks + " FAILURES=" + failures.size());
            finished.set(true);
            if (!display.isDisposed()) display.asyncExec(() -> {
                if (!shell.isDisposed()) shell.dispose();
            });
        }, "swt-acceptance");
        worker.setDaemon(true);
        worker.start();

        // Run the SWT event loop on the main thread so worker syncExec calls are dispatched promptly.
        while (!shell.isDisposed()) {
            if (!display.readAndDispatch()) {
                display.sleep();
            }
        }
        if (!finished.get()) {
            System.err.println("SWT window closed before acceptance checks finished");
            exitCode.set(1);
            browser.close();
        }
        display.dispose();
        System.exit(exitCode.get());
    }

    private static void runChecks() throws Exception {
        Thread.sleep(1500);   // Wait for initial frame render
        display.syncExec(() -> {
            Point preferred = canvas.computeSize(SWT.DEFAULT, SWT.DEFAULT, false);
            check("Width-only hint preserves default height", canvas.computeSize(701, SWT.DEFAULT, false)
                    .equals(new Point(701, preferred.y)));
            check("Height-only hint preserves default width", canvas.computeSize(SWT.DEFAULT, 509, false)
                    .equals(new Point(preferred.x, 509)));
            check("Both hints adopted per dimension", canvas.computeSize(701, 509, false).equals(new Point(701, 509)));
        });

        // ---------------------------------------------------------------- 1. Rendering
        System.out.println("1. Load real web page and verify frame color");
        int[] first = FrameChecks.read(browser.frameBuffer());
        int width = browser.frameBuffer().width();
        int height = browser.frameBuffer().height();
        FrameChecks.savePng(first, width, height, OUTPUT_DIR.resolve("1-first-frame.png"));
        check("Rendered frame is not a blank solid color", !FrameChecks.isBlank(first, width, height));

        double scale = browser.frameBuffer().scaleFactor();
        // Sample the center of the top-left color swatch (logical coordinates multiplied by scale factor).
        int swatch = (int) (UiTestPage.SWATCH_SIZE / 2 * scale);
        int actual = FrameChecks.rgbAt(first, width, swatch, swatch);
        check(String.format("Top-left swatch color matches: frame #%06X vs expected #%06X",
                        actual, UiTestPage.SWATCH_COLOR),
                FrameChecks.colorClose(actual, UiTestPage.SWATCH_COLOR, 8));

        // ---------------------------------------------------------------- 2. Mouse
        System.out.println();
        System.out.println("2. Link click navigation and mouse wheel scrolling");
        clickAt(UiTestPage.LINK_X, UiTestPage.LINK_Y);
        Thread.sleep(2500);
        String title = browser.title();
        check("Clicking link navigated to new page titled \"" + title + "\"", "Second Page".equals(title));
        int[] afterClick = FrameChecks.read(browser.frameBuffer());
        FrameChecks.savePng(afterClick, browser.frameBuffer().width(), browser.frameBuffer().height(),
                OUTPUT_DIR.resolve("2-after-click.png"));
        check("Rendered frame changed after click navigation", !FrameChecks.same(first, afterClick));

        browser.goBack().get(5, TimeUnit.SECONDS);
        Thread.sleep(2000);

        // SWT MouseWheel count is in lines; positive scrolls up, so negative scrolls down.
        scrollLines(-45);
        Thread.sleep(1200);
        long scrolledBy = toLong(browser.executeJavaScript("window.__scrolled").get(5, TimeUnit.SECONDS));
        check("Mouse wheel scrolled page down; page reported scrollY = " + scrolledBy, scrolledBy > 100);
        FrameChecks.savePng(FrameChecks.read(browser.frameBuffer()),
                browser.frameBuffer().width(), browser.frameBuffer().height(),
                OUTPUT_DIR.resolve("2-after-scroll.png"));

        // ---------------------------------------------------------------- 3. Keyboard
        System.out.println();
        System.out.println("3. Typing into text input delivers characters accurately");
        browser.executeJavaScript("window.scrollTo(0, 0)").get(5, TimeUnit.SECONDS);
        Thread.sleep(600);
        clickAt(UiTestPage.INPUT_X, UiTestPage.INPUT_Y);
        Thread.sleep(600);
        String typed = "Hello-2026";
        type(typed);
        Thread.sleep(1000);
        Object value = browser.executeJavaScript("window.__typed").get(5, TimeUnit.SECONDS);
        check("Input field received \"" + value + "\" matching typed \"" + typed + "\"", typed.equals(value));
        FrameChecks.savePng(FrameChecks.read(browser.frameBuffer()),
                browser.frameBuffer().width(), browser.frameBuffer().height(),
                OUTPUT_DIR.resolve("3-after-typing.png"));

        // ---------------------------------------------------------------- 4. Resize and HiDPI
        System.out.println();
        System.out.println("4. Window resize updates frame size and preserves Retina sharpness");
        double screenScale = onSwt(() -> canvas.getMonitor().getZoom() / 100.0);
        check(String.format("Host renders at monitor scale factor: monitor %.2fx, frame %.2fx",
                        screenScale, browser.frameBuffer().scaleFactor()),
                Math.abs(browser.frameBuffer().scaleFactor() - screenScale) < 0.01);
        check(String.format("Physical frame width equals logical width * scale: %d = %d x %.2f",
                        browser.frameBuffer().width(), browser.frameBuffer().logicalWidth(), screenScale),
                browser.frameBuffer().width()
                        == (int) Math.round(browser.frameBuffer().logicalWidth() * screenScale));

        if (screenScale > 1.5) {
            checkSharpness(screenScale);
        } else {
            System.out.println("  (Current monitor is not HiDPI/Retina; skipping sharpness check)");
        }

        onSwt(() -> {
            org.eclipse.swt.graphics.Rectangle bounds = shell.getBounds();
            shell.setSize(bounds.width - 220, bounds.height - 140);
            return null;
        });
        Thread.sleep(2500);
        int canvasWidth = onSwt(() -> canvas.getSize().x);
        int canvasHeight = onSwt(() -> canvas.getSize().y);
        check(String.format("Logical frame size settled to resized widget: widget %dx%d, frame %dx%d",
                        canvasWidth, canvasHeight,
                        browser.frameBuffer().logicalWidth(), browser.frameBuffer().logicalHeight()),
                onSwt(canvas::sizeSettled));
        int[] resized = FrameChecks.read(browser.frameBuffer());
        FrameChecks.savePng(resized, browser.frameBuffer().width(), browser.frameBuffer().height(),
                OUTPUT_DIR.resolve("4-after-resize.png"));
        check("Frame remains non-blank after resize",
                !FrameChecks.isBlank(resized, browser.frameBuffer().width(), browser.frameBuffer().height()));
        System.out.printf("  Resize negotiations: %d, failures: %d, total frames displayed: %d%n",
                canvas.resizeNegotiations(), canvas.negotiationFailures(), canvas.framesDisplayed());
        check("Zero resize negotiation failures", canvas.negotiationFailures() == 0);
    }

    /**
     * Quantifies HiDPI sharpness by comparing horizontal adjacent-pixel luminance edge energy
     * between a frame rendered at native Retina scale and a 1x frame upscaled to the same size.
     */
    private static void checkSharpness(double screenScale) throws Exception {
        int logicalWidth = browser.frameBuffer().logicalWidth();
        int logicalHeight = browser.frameBuffer().logicalHeight();
        int physicalWidth = browser.frameBuffer().width();
        int physicalHeight = browser.frameBuffer().height();
        int[] retina = FrameChecks.read(browser.frameBuffer());
        FrameChecks.savePng(retina, physicalWidth, physicalHeight,
                OUTPUT_DIR.resolve("4-native-scale-render.png"));

        browser.resize(logicalWidth, logicalHeight, 1.0).get(10, TimeUnit.SECONDS);
        Thread.sleep(2000);
        int[] plain = FrameChecks.read(browser.frameBuffer());
        int[] stretched = FrameChecks.scaleTo(plain, browser.frameBuffer().width(),
                browser.frameBuffer().height(), physicalWidth, physicalHeight);
        FrameChecks.savePng(stretched, physicalWidth, physicalHeight,
                OUTPUT_DIR.resolve("4-1x-stretched-render.png"));

        double sharp = FrameChecks.edgeEnergy(retina, physicalWidth, physicalHeight);
        double blurry = FrameChecks.edgeEnergy(stretched, physicalWidth, physicalHeight);
        System.out.printf("  At %dx%d physical pixels: native edge energy %.1f vs upscaled 1x %.1f%n",
                physicalWidth, physicalHeight, sharp, blurry);
        check("Native HiDPI render has significantly higher edge detail than upscaled 1x", sharp > blurry * 1.15);

        browser.resize(logicalWidth, logicalHeight, screenScale).get(10, TimeUnit.SECONDS);
        Thread.sleep(1500);
    }

    // ---------------------------------------------------------------- Synthetic input

    /** Dispatches a synthetic left click at widget coordinates (x, y). */
    private static void clickAt(int x, int y) throws Exception {
        onSwt(() -> {
            canvas.notifyListeners(SWT.MouseMove, mouseEvent(x, y, 0, 0));
            canvas.notifyListeners(SWT.MouseDown, mouseEvent(x, y, 1, 1));
            canvas.notifyListeners(SWT.MouseUp, mouseEvent(x, y, 1, 1));
            return null;
        });
    }

    /** Dispatches a synthetic mouse wheel scroll at widget center (negative {@code lines} scrolls down). */
    private static void scrollLines(int lines) throws Exception {
        onSwt(() -> {
            Event event = mouseEvent(canvas.getSize().x / 2, canvas.getSize().y / 2, 0, lines);
            canvas.notifyListeners(SWT.MouseWheel, event);
            return null;
        });
    }

    /** Types characters one by one via synthetic SWT KeyDown and KeyUp events. */
    private static void type(String text) throws Exception {
        for (char c : text.toCharArray()) {
            int keyCode = swtKeyCodeFor(c);
            int stateMask = Character.isUpperCase(c) ? SWT.SHIFT : 0;
            onSwt(() -> {
                canvas.notifyListeners(SWT.KeyDown, keyEvent(keyCode, c, stateMask));
                canvas.notifyListeners(SWT.KeyUp, keyEvent(keyCode, c, stateMask));
                return null;
            });
            Thread.sleep(40);
        }
    }

    /** Printable SWT keyCodes use the unmodified (lowercase) ASCII character code. */
    private static int swtKeyCodeFor(char c) {
        return Character.isUpperCase(c) ? Character.toLowerCase(c) : c;
    }

    private static Event mouseEvent(int x, int y, int button, int count) {
        Event event = new Event();
        event.widget = canvas;
        event.x = x;
        event.y = y;
        event.button = button;
        event.count = count;
        return event;
    }

    private static Event keyEvent(int keyCode, char character, int stateMask) {
        Event event = new Event();
        event.widget = canvas;
        event.keyCode = keyCode;
        event.character = character;
        event.stateMask = stateMask;
        return event;
    }

    // ---------------------------------------------------------------- Helpers

    /** Executes an action synchronously on the SWT UI thread and awaits completion. */
    private static <T> T onSwt(Callable<T> action) throws Exception {
        CompletableFuture<T> result = new CompletableFuture<>();
        display.syncExec(() -> {
            try {
                result.complete(action.call());
            } catch (Exception e) {
                result.completeExceptionally(e);
            }
        });
        return result.get(30, TimeUnit.SECONDS);
    }

    private static long toLong(Object value) {
        return value instanceof Number number ? number.longValue() : -1;
    }

    private static void check(String description, boolean passed) {
        checks++;
        System.out.println((passed ? "  PASS  " : "  FAIL  ") + description);
        if (!passed) {
            failures.add(description);
        }
    }
}
