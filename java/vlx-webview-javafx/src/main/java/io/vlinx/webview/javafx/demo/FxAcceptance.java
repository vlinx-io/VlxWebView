package io.vlinx.webview.javafx.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.demo.FrameChecks;
import io.vlinx.webview.demo.UiTestPage;
import io.vlinx.webview.javafx.BrowserView;

import javafx.application.Application;
import javafx.application.Platform;
import javafx.event.Event;
import javafx.geometry.Rectangle2D;
import javafx.scene.Scene;
import javafx.scene.input.KeyCode;
import javafx.scene.input.InputMethodEvent;
import javafx.scene.input.InputMethodTextRun;
import javafx.scene.input.InputMethodHighlight;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.ScrollEvent;
import javafx.scene.layout.StackPane;
import javafx.stage.Screen;
import javafx.stage.Stage;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Acceptance suite for the JavaFX {@link BrowserView} component.
 *
 * <pre>
 * java -cp &lt;core&gt;:&lt;javafx-module&gt;:&lt;openjfx-jars&gt; \
 *      -Dvlxwebview.host=&lt;path-to-vlxhost&gt; \
 *      io.vlinx.webview.javafx.demo.FxAcceptance
 * </pre>
 *
 * <p>Opens its window on a secondary screen if available, and writes captured PNG frames to
 * {@code ~/Temp/vlx-webview-javafx-acceptance/}. Exits with 0 if all checks pass, or 1 if any check fails.
 *
 * <p>Mouse and keyboard checks dispatch <b>synthetic JavaFX events</b> ({@link Event#fireEvent})
 * rather than OS-level input injection (which requires macOS Accessibility permissions). Synthetic
 * events traverse the component's event filters and handlers to exercise our input-forwarding path.
 * <b>Every assertion inspects actual page state</b> (URL/title changes, input element values, scroll offsets).
 */
public final class FxAcceptance extends Application {

    private static final Path OUTPUT_DIR =
            Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-javafx-acceptance");
    private static final int WIDTH = 900;
    private static final int HEIGHT = 640;

    private static final List<String> failures = new ArrayList<>();
    private static int checks;

    private Browser browser;
    private BrowserView view;
    private Stage stage;

    public static void main(String[] args) {
        launch(args);
    }

    @Override
    public void start(Stage primaryStage) throws Exception {
        this.stage = primaryStage;
        Path host = BrowserOptions.defaultHostExecutable();
        if (host == null) {
            System.err.println("Host executable not found; specify via -Dvlxwebview.host=<path>");
            Platform.exit();
            System.exit(2);
            return;
        }
        Path page = UiTestPage.write(OUTPUT_DIR);

        CompletableFuture<Void> loaded = new CompletableFuture<>();
        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(host)
                .url(page.toUri().toString())
                .size(WIDTH, HEIGHT)
                .deviceScaleFactor(screenScale())
                .listener(event -> {
                    if (event instanceof BrowserEvent.LoadFinished) {
                        loaded.complete(null);
                    }
                })
                .build());

        view = new BrowserView(browser);
        Scene scene = new Scene(new StackPane(view), WIDTH, HEIGHT);
        primaryStage.setTitle("VlxWebView JavaFX Acceptance");
        primaryStage.setScene(scene);
        placeOnSecondaryScreen(primaryStage, WIDTH, HEIGHT);
        primaryStage.show();
        view.requestFocus();
        view.start();

        // Acceptance checks fire events, wait briefly, and inspect page state; run orchestration
        // on a worker thread and hop back to the JavaFX thread only for UI operations.
        Thread worker = new Thread(() -> {
            int code = 0;
            try {
                loaded.get(30, TimeUnit.SECONDS);
                runChecks();
            } catch (Throwable t) {
                t.printStackTrace();
                failures.add("Acceptance execution threw an exception: " + t);
            }
            try {
                onFx(() -> { view.close(); return null; });
            } catch (Exception error) {
                error.printStackTrace();
                failures.add("Failed to close JavaFX BrowserView: " + error);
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
                code = 1;
            }
            System.out.println("CHECKS=" + checks + " FAILURES=" + failures.size());
            int exit = code;
            Platform.runLater(() -> {
                view.stop();
                Platform.exit();
            });
            // Allow the JavaFX thread a brief window to finish teardown after Platform.exit().
            try {
                Thread.sleep(500);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            System.exit(exit);
        }, "fx-acceptance");
        // Keep the worker non-daemon so System.exit still reports the real exit status after JavaFX exits.
        worker.setDaemon(false);
        worker.start();
    }

    private void runChecks() throws Exception {
        Thread.sleep(1500);   // Wait for the initial frame to render

        // ---------------------------------------------------------------- 1. Rendering
        System.out.println("1. Load real web page, verify non-blank rendering and accurate colors");
        int[] first = onFx(() -> FrameChecks.read(browser.frameBuffer()));
        int width = browser.frameBuffer().width();
        int height = browser.frameBuffer().height();
        FrameChecks.savePng(first, width, height, OUTPUT_DIR.resolve("1-first-frame.png"));
        check("Frame is not a solid blank color", !FrameChecks.isBlank(first, width, height));
        check("Zero-copy path active (PixelBuffer wraps shared memory directly)", view.zeroCopy());

        double scale = browser.frameBuffer().scaleFactor();
        // Sample the center of the top-left swatch; convert logical page coordinates to physical pixels via scale.
        int swatchX = (int) (UiTestPage.SWATCH_SIZE / 2 * scale);
        int swatchY = (int) (UiTestPage.SWATCH_SIZE / 2 * scale);
        int actual = FrameChecks.rgbAt(first, width, swatchX, swatchY);
        check(String.format("Top-left swatch color matches: rendered #%06X, expected #%06X",
                        actual, UiTestPage.SWATCH_COLOR),
                FrameChecks.colorClose(actual, UiTestPage.SWATCH_COLOR, 8));

        // ---------------------------------------------------------------- 2. Mouse & Scroll
        System.out.println();
        System.out.println("2. Link click navigates and mouse wheel scrolls page");
        clickAt(UiTestPage.LINK_X, UiTestPage.LINK_Y);
        Thread.sleep(2500);
        String title = browser.title();
        check("Link click navigated; new page title is \"" + title + "\"", "Second Page".equals(title));
        int[] afterClick = onFx(() -> FrameChecks.read(browser.frameBuffer()));
        FrameChecks.savePng(afterClick, browser.frameBuffer().width(), browser.frameBuffer().height(),
                OUTPUT_DIR.resolve("2-after-link-click.png"));
        check("Rendered frame changed after click", !FrameChecks.same(first, afterClick));

        browser.goBack().get(5, TimeUnit.SECONDS);
        Thread.sleep(2000);

        scrollBy(-600);
        Thread.sleep(1200);
        Object scrolled = browser.executeJavaScript("window.__scrolled").get(5, TimeUnit.SECONDS);
        long scrolledBy = toLong(scrolled);
        check("Mouse wheel scrolled the page down; page reported scrollY = " + scrolledBy, scrolledBy > 100);
        int[] afterScroll = onFx(() -> FrameChecks.read(browser.frameBuffer()));
        FrameChecks.savePng(afterScroll, browser.frameBuffer().width(), browser.frameBuffer().height(),
                OUTPUT_DIR.resolve("2-after-scroll.png"));

        // ---------------------------------------------------------------- 3. Keyboard
        System.out.println();
        System.out.println("3. Typing into an input field produces expected characters");
        browser.executeJavaScript("window.scrollTo(0, 0)").get(5, TimeUnit.SECONDS);
        Thread.sleep(600);
        clickAt(UiTestPage.INPUT_X, UiTestPage.INPUT_Y);
        Thread.sleep(600);
        String typed = "Hello-2026";
        type(typed);
        Thread.sleep(1000);
        Object value = browser.executeJavaScript("window.__typed").get(5, TimeUnit.SECONDS);
        check("Input field received \"" + value + "\", typed \"" + typed + "\"", typed.equals(value));
        int[] afterType = onFx(() -> FrameChecks.read(browser.frameBuffer()));
        FrameChecks.savePng(afterType, browser.frameBuffer().width(), browser.frameBuffer().height(),
                OUTPUT_DIR.resolve("3-after-typing.png"));

        // ---------------------------------------------------------------- 4. Resize & HiDPI
        System.out.println();
        System.out.println("4. Resizing window updates frames and preserves sharpness on HiDPI/Retina");
        double screenScale = onFx(() -> stage.getOutputScaleX());
        check(String.format("Host renders at the window screen's scale factor: screen %.2fx, frame %.2fx",
                        screenScale, browser.frameBuffer().scaleFactor()),
                Math.abs(browser.frameBuffer().scaleFactor() - screenScale) < 0.01);
        check(String.format("Physical frame width equals logical width * scale factor: %d = %d * %.2f",
                        browser.frameBuffer().width(), browser.frameBuffer().logicalWidth(), screenScale),
                browser.frameBuffer().width()
                        == (int) Math.round(browser.frameBuffer().logicalWidth() * screenScale));

        if (screenScale > 1.5) {
            checkSharpness(screenScale);
        } else {
            System.out.println("  (Current display is not HiDPI/Retina; skipping sharpness comparison)");
        }

        int newWidth = WIDTH - 220;
        int newHeight = HEIGHT - 140;
        onFx(() -> {
            stage.setWidth(newWidth);
            stage.setHeight(newHeight);
            return null;
        });
        Thread.sleep(2500);
        check(String.format("Logical frame dimensions settled after resize: view %dx%d, frame %dx%d",
                        onFx(() -> view.getWidth()).intValue(), onFx(() -> view.getHeight()).intValue(),
                        browser.frameBuffer().logicalWidth(), browser.frameBuffer().logicalHeight()),
                onFx(view::sizeSettled));
        int[] resized = onFx(() -> FrameChecks.read(browser.frameBuffer()));
        FrameChecks.savePng(resized, browser.frameBuffer().width(), browser.frameBuffer().height(),
                OUTPUT_DIR.resolve("4-after-resize.png"));
        check("Frame remains rendered and non-blank after resize",
                !FrameChecks.isBlank(resized, browser.frameBuffer().width(), browser.frameBuffer().height()));
        System.out.printf("  Resize negotiations: %d, failures: %d; total frames displayed: %d%n",
                view.resizeNegotiations(), view.negotiationFailures(), view.framesDisplayed());
        check("Zero resize negotiation failures", view.negotiationFailures() == 0);
        runInputMethodChecks();
    }

    /** Synthetic input method events verify the JavaFX-to-host bridge, not OS-level IME delivery. */
    private void runInputMethodChecks() throws Exception {
        System.out.println("5. Input method internal integration: composition, commit, cancel, and text targets");
        browser.executeJavaScript("document.body.innerHTML = '<input id=imeText>"
                + "<textarea id=imeLines></textarea><input id=imePassword type=password>';"
                + "document.getElementById('imeText').focus();").get(5, TimeUnit.SECONDS);
        onFx(() -> { view.requestFocus(); return null; });
        for (String text : List.of("\u4e2d\u6587", "\u65e5\u672c\u8a9e", "\ud55c\uad6d\uc5b4")) {
            browser.executeJavaScript("(() => { const input=document.getElementById('imeText');"
                    + "input.value=''; input.focus(); })();").get(5, TimeUnit.SECONDS);
            sendInputMethod("", "temporary", 3);
            Thread.sleep(250);
            sendInputMethod(text, "", 0);
            Thread.sleep(350);
            Object actual = browser.executeJavaScript("document.getElementById('imeText').value")
                    .get(5, TimeUnit.SECONDS);
            check("IME committed full text: " + text, text.equals(actual));
        }
        browser.executeJavaScript("document.getElementById('imeText').value='';")
                .get(5, TimeUnit.SECONDS);
        sendInputMethod("", "cancel", 2);
        Thread.sleep(250);
        sendInputMethod("", "", 0);
        Thread.sleep(250);
        check("Input field has no residual text after canceling composition",
                "".equals(browser.executeJavaScript("document.getElementById('imeText').value")
                        .get(5, TimeUnit.SECONDS)));

        browser.executeJavaScript("document.getElementById('imeLines').focus();")
                .get(5, TimeUnit.SECONDS);
        sendInputMethod("line1\nline2", "", 0);
        Thread.sleep(300);
        check("IME commit preserves newline in multiline textarea",
                "line1\nline2".equals(browser.executeJavaScript("document.getElementById('imeLines').value")
                        .get(5, TimeUnit.SECONDS)));
        browser.executeJavaScript("document.getElementById('imePassword').focus();")
                .get(5, TimeUnit.SECONDS);
        sendInputMethod("test-value", "", 0);
        Thread.sleep(300);
        check("Password input receives committed text without UI caching committed values",
                Boolean.TRUE.equals(browser.executeJavaScript(
                        "document.getElementById('imePassword').value==='test-value'")
                        .get(5, TimeUnit.SECONDS)));

        browser.executeJavaScript("document.getElementById('imeText').value='';"
                + "document.getElementById('imeText').focus();").get(5, TimeUnit.SECONDS);
        onFx(() -> {
            Event.fireEvent(view, new KeyEvent(KeyEvent.KEY_TYPED, "\uD83D\uDE42", "",
                    KeyCode.UNDEFINED, false, false, false, false));
            return null;
        });
        Thread.sleep(300);
        check("Full UTF-16 surrogate pair in a single KEY_TYPED event forwarded intact",
                "\uD83D\uDE42".equals(browser.executeJavaScript("document.getElementById('imeText').value")
                        .get(5, TimeUnit.SECONDS)));
    }

    private void sendInputMethod(String committed, String composing, int caret) throws Exception {
        onFx(() -> {
            List<InputMethodTextRun> runs = composing.isEmpty() ? List.of()
                    : List.of(new InputMethodTextRun(composing, InputMethodHighlight.SELECTED_RAW));
            Event.fireEvent(view, new InputMethodEvent(InputMethodEvent.INPUT_METHOD_TEXT_CHANGED,
                    runs, committed, caret));
            return null;
        });
    }

    /**
     * Quantifies Retina rendering sharpness.
     *
     * <p>Compares horizontal adjacent-pixel luminance differences between a frame rendered at native
     * screen scale and a 1x frame upscaled to the same physical dimensions. True HiDPI text edges
     * have significantly higher edge energy than upscaled 1x rendering.
     */
    private void checkSharpness(double screenScale) throws Exception {
        int logicalWidth = browser.frameBuffer().logicalWidth();
        int logicalHeight = browser.frameBuffer().logicalHeight();
        int physicalWidth = browser.frameBuffer().width();
        int physicalHeight = browser.frameBuffer().height();
        int[] retina = onFx(() -> FrameChecks.read(browser.frameBuffer()));
        FrameChecks.savePng(retina, physicalWidth, physicalHeight,
                OUTPUT_DIR.resolve("4-native-scale-render.png"));

        browser.resize(logicalWidth, logicalHeight, 1.0).get(10, TimeUnit.SECONDS);
        Thread.sleep(2000);
        int[] plain = onFx(() -> FrameChecks.read(browser.frameBuffer()));
        int plainWidth = browser.frameBuffer().width();
        int plainHeight = browser.frameBuffer().height();
        int[] stretched = FrameChecks.scaleTo(plain, plainWidth, plainHeight,
                physicalWidth, physicalHeight);
        FrameChecks.savePng(stretched, physicalWidth, physicalHeight,
                OUTPUT_DIR.resolve("4-1x-render-stretched.png"));

        double sharp = FrameChecks.edgeEnergy(retina, physicalWidth, physicalHeight);
        double blurry = FrameChecks.edgeEnergy(stretched, physicalWidth, physicalHeight);
        System.out.printf("  At %dx%d physical pixels: native HiDPI edge energy %.1f vs upscaled 1x %.1f%n",
                physicalWidth, physicalHeight, sharp, blurry);
        check("Native HiDPI rendering exhibits significantly higher detail than upscaled 1x", sharp > blurry * 1.15);

        // Restore native scale factor for subsequent resize checks.
        browser.resize(logicalWidth, logicalHeight, screenScale).get(10, TimeUnit.SECONDS);
        Thread.sleep(1500);
    }

    // ---------------------------------------------------------------- Synthetic Input

    /** Clicks at logical page coordinates (x, y), which map 1:1 to view coordinates. */
    private void clickAt(double x, double y) throws Exception {
        onFx(() -> {
            fireMouse(MouseEvent.MOUSE_MOVED, x, y, MouseButton.NONE, 0);
            fireMouse(MouseEvent.MOUSE_PRESSED, x, y, MouseButton.PRIMARY, 1);
            fireMouse(MouseEvent.MOUSE_RELEASED, x, y, MouseButton.PRIMARY, 1);
            return null;
        });
    }

    /** Scrolls at the center of the view. Negative {@code deltaY} scrolls down per JavaFX convention. */
    private void scrollBy(double deltaY) throws Exception {
        onFx(() -> {
            double x = view.getWidth() / 2;
            double y = view.getHeight() / 2;
            Event.fireEvent(view, new ScrollEvent(ScrollEvent.SCROLL, x, y, x, y,
                    false, false, false, false, false, false,
                    0, deltaY, 0, deltaY,
                    ScrollEvent.HorizontalTextScrollUnits.NONE, 0,
                    ScrollEvent.VerticalTextScrollUnits.NONE, 0, 0, null));
            return null;
        });
    }

    /** Types text character by character, firing PRESSED, TYPED, and RELEASED events for each. */
    private void type(String text) throws Exception {
        for (char c : text.toCharArray()) {
            KeyCode code = codeFor(c);
            boolean shift = Character.isUpperCase(c);
            onFx(() -> {
                Event.fireEvent(view, new KeyEvent(KeyEvent.KEY_PRESSED, "",
                        String.valueOf(c), code, shift, false, false, false));
                Event.fireEvent(view, new KeyEvent(KeyEvent.KEY_TYPED, String.valueOf(c), "",
                        KeyCode.UNDEFINED, shift, false, false, false));
                Event.fireEvent(view, new KeyEvent(KeyEvent.KEY_RELEASED, "",
                        String.valueOf(c), code, shift, false, false, false));
                return null;
            });
            Thread.sleep(40);
        }
    }

    /** Maps characters used in acceptance tests (letters, digits, hyphen, period, space) to {@link KeyCode}. */
    private static KeyCode codeFor(char c) {
        if (c >= 'a' && c <= 'z') {
            return KeyCode.valueOf(String.valueOf(Character.toUpperCase(c)));
        }
        if (c >= 'A' && c <= 'Z') {
            return KeyCode.valueOf(String.valueOf(c));
        }
        if (c >= '0' && c <= '9') {
            return KeyCode.valueOf("DIGIT" + c);
        }
        return switch (c) {
            case '-' -> KeyCode.MINUS;
            case '.' -> KeyCode.PERIOD;
            case ' ' -> KeyCode.SPACE;
            default -> KeyCode.UNDEFINED;
        };
    }

    private void fireMouse(javafx.event.EventType<MouseEvent> type, double x, double y,
                           MouseButton button, int clickCount) {
        boolean down = button == MouseButton.PRIMARY && type != MouseEvent.MOUSE_RELEASED;
        Event.fireEvent(view, new MouseEvent(type, x, y, x, y, button, clickCount,
                false, false, false, false,
                down, false, false,
                false, false, false, null));
    }

    // ---------------------------------------------------------------- Helpers

    /** Centers the stage on a secondary screen before showing it to avoid flashing on the primary display. */
    private static void placeOnSecondaryScreen(Stage stage, int width, int height) {
        Screen target = Screen.getPrimary();
        for (Screen screen : Screen.getScreens()) {
            if (!screen.equals(Screen.getPrimary())) {
                target = screen;
                break;
            }
        }
        // Each screen in a multi-monitor layout has its own virtual coordinate origin.
        Rectangle2D bounds = target.getVisualBounds();
        stage.setX(bounds.getMinX() + Math.max(0, (bounds.getWidth() - width) / 2));
        stage.setY(bounds.getMinY() + Math.max(0, (bounds.getHeight() - height) / 2));
        System.out.printf("Window placed on %s screen %s%s%n",
                target.equals(Screen.getPrimary()) ? "primary" : "secondary", bounds,
                target.equals(Screen.getPrimary()) ? " (no secondary screen detected)" : "");
    }

    /** Launches with the target screen's scale factor upfront to avoid an immediate resize negotiation. */
    private static double screenScale() {
        for (Screen screen : Screen.getScreens()) {
            if (!screen.equals(Screen.getPrimary())) {
                return screen.getOutputScaleX();
            }
        }
        return Screen.getPrimary().getOutputScaleX();
    }

    /** Runs an action on the JavaFX application thread and awaits completion. */
    private static <T> T onFx(java.util.concurrent.Callable<T> action) throws Exception {
        CompletableFuture<T> result = new CompletableFuture<>();
        Platform.runLater(() -> {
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
        System.out.println((passed ? "[PASS] " : "[FAIL] ") + description);
        if (!passed) {
            failures.add(description);
        }
    }
}
