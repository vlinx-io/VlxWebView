package io.vlinx.webview.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.ContextMenuParams;
import io.vlinx.webview.CursorType;
import io.vlinx.webview.DragOperations;
import io.vlinx.webview.FileDialogRequest;
import io.vlinx.webview.MouseButton;
import io.vlinx.webview.PopupLayer;
import io.vlinx.webview.swing.BrowserPanel;

import javax.imageio.ImageIO;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/**
 * Page-level acceptance suite: exercises nine fundamental browser features against a live rendered
 * web page.
 *
 * <pre>
 * java -cp target/classes -Dvlxwebview.host=&lt;path-to-vlxhost&gt; \
 *      io.vlinx.webview.demo.PageAcceptance
 * </pre>
 *
 * <p>Test pages are served via a custom scheme (see {@link PageAssets}), so loading the initial
 * fixture also verifies custom scheme registration and subresource loading.
 *
 * <p>Opens a real Swing window (placed on a secondary display when available) because popup layer
 * compositing, cursor shape updates, and drag-and-drop all run through the Swing component pipeline.
 *
 * <p>Exits with code 0 when all checks pass, or 1 if any check fails. Captured screenshots are
 * written to {@code ~/Temp/vlx-webview-page-acceptance/}.
 */
public final class PageAcceptance {

    private static final Path WORK_DIR =
            Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-page-acceptance");

    private static final List<String> failures = new ArrayList<>();
    /** Items blocked by known external/platform limitations, tracked separately from failures. */
    private static final List<String> blockedItems = new ArrayList<>();
    private static final List<BrowserEvent> events = new CopyOnWriteArrayList<>();

    private static Browser browser;
    private static BrowserPanel panel;

    public static void main(String[] args) throws Exception {
        Path host = BrowserOptions.defaultHostExecutable();
        if (host == null) {
            System.err.println("Host executable not found; specify via -Dvlxwebview.host=<path>");
            System.exit(2);
        }
        Files.createDirectories(WORK_DIR);
        DemoScreen.printScreens();

        CompletableFuture<Void> loaded = new CompletableFuture<>();
        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(host)
                .schemeHandler(PageAssets.SCHEME, PageAssets.handler())
                .url(PageAssets.INDEX_URL)
                .size(900, 640)
                .listener(event -> {
                    events.add(event);
                    if (event instanceof BrowserEvent.LoadFinished finished
                            && finished.url().endsWith("index.html")) {
                        loaded.complete(null);
                    }
                })
                .build());

        JFrame frame = new JFrame("VlxWebView Page Acceptance");
        try {
            loaded.get(30, TimeUnit.SECONDS);
            openWindow(frame);
            waitForFrames(3);

            checkCustomScheme();
            checkPopup();
            checkCursor();
            checkNavigation();
            checkLoadFailure();
            checkContextMenu();
            checkTargetBlank();
            checkFileDialog();
            checkFileDrop();
        } finally {
            SwingUtilities.invokeAndWait(() -> {
                if (panel != null) {
                    panel.close();
                }
                frame.dispose();
            });
            browser.close();
        }

        System.out.println();
        if (!blockedItems.isEmpty()) {
            System.out.println(blockedItems.size() + " item(s) blocked by external limitations:");
            blockedItems.forEach(item -> System.out.println("  - " + item));
            System.out.println();
        }
        if (failures.isEmpty()) {
            System.out.println("All remaining checks passed.");
            System.exit(0);
        }
        System.out.println(failures.size() + " check(s) failed:");
        failures.forEach(item -> System.out.println("  - " + item));
        System.exit(1);
    }

    // ---------------------------------------------------------------- 1. Custom Scheme

    /** Verifies custom scheme registration: the main document, script, and image load via {@code app://}. */
    private static void checkCustomScheme() throws Exception {
        // Reaching this point already proves the main document loaded over app://.
        check("Page URL uses custom scheme", String.valueOf(js("location.href")).startsWith("app://"));
        check("Script loaded via custom scheme executed", Boolean.TRUE.equals(js("window.__vlxScriptLoaded === true")));
        Object width = js("document.getElementById('pic').naturalWidth");
        check("Image loaded via custom scheme decoded (naturalWidth=" + width + ")",
                width instanceof Number number && number.intValue() == 64);
    }

    // ---------------------------------------------------------------- 2. Popup Overlays

    /**
     * Verifies popup overlays: opening, selection, clean dismissal, and ensuring that
     * <b>repainting the main view while a popup is open does not overwrite the popup layer</b>.
     *
     * <p>Exercises both {@code <select>} (see {@link #checkSelectPopup()}) and the Blink-rendered
     * date picker, which uses the {@code OnPopupShow} / {@code OnPopupSize} / {@code PET_POPUP}
     * pipeline across all platforms.
     */
    private static void checkPopup() throws Exception {
        checkSelectPopup();

        Rectangle day = rectOf("day");
        BufferedImage before = renderPanel();

        // Click the calendar icon near the right edge of the date input.
        clickAt(day.x + day.width - 10, day.y + day.height / 2);

        boolean shown = awaitEvent(BrowserEvent.PopupVisibilityChanged.class,
                BrowserEvent.PopupVisibilityChanged::visible, 5000) != null;
        check("Popup reported visible after clicking date input", shown);
        if (!shown) {
            return;
        }
        PopupLayer popup = awaitPopupPainted(5000);
        check("Popup produced a frame and reported bounds", popup != null);
        if (popup == null) {
            return;
        }
        System.out.printf("  Popup bounds %s, pixels %dx%d, scale %.1fx%n", popup.bounds(),
                popup.frames().width(), popup.frames().height(), popup.frames().scaleFactor());
        check("Popup pixel width equals logical width times scale factor",
                popup.frames().width()
                        == Math.round(popup.bounds().width * popup.frames().scaleFactor()));

        BufferedImage opened = renderPanel();
        save(before, "popup-0-before-open.png");
        save(opened, "popup-1-opened.png");
        Rectangle area = clip(popup.bounds(), opened);
        // The threshold is a few percent because both the calendar popup and the underlying page
        // have white backgrounds; only borders, grid lines, and digits differ in color.
        double appeared = differingRatio(before, opened, area);
        check(String.format("Popup region changed after opening, confirming overlay composition (diff %.1f%%)",
                appeared * 100), appeared > 0.05);

        // Repaint the Swing component without changing page content to verify paintComponent
        // re-composites the popup layer on every paint pass.
        SwingUtilities.invokeAndWait(() -> panel.repaint());
        BufferedImage repainted = renderPanel();
        check("Popup remains intact after standalone component repaint",
                differingRatio(opened, repainted, area) < 0.02);

        // Trigger a new main-view frame by changing the top banner color outside the popup bounds.
        // This guards against main-frame updates overwriting the active popup overlay.
        long framesBefore = panel.framesDisplayed();
        js("document.getElementById('banner').style.background = '#2d6cdf'");
        waitUntil(() -> panel.framesDisplayed() > framesBefore + 1, 3000);
        BufferedImage afterRepaint = renderPanel();
        save(afterRepaint, "popup-2-after-main-repaint.png");
        check("Popup region remains intact after main frame update (not overwritten)",
                differingRatio(opened, afterRepaint, area) < 0.02);

        // Click inside the calendar grid to pick a date; any non-empty value confirms hit-testing.
        Rectangle bounds = popup.bounds();
        clickAt(bounds.x + bounds.width / 2, bounds.y + bounds.height / 2 + 20);
        boolean hidden = awaitEvent(BrowserEvent.PopupVisibilityChanged.class,
                event -> !event.visible(), 5000) != null;
        check("Popup dismissed after date selection", hidden);
        Object value = waitForValue(() -> js("document.getElementById('day').value"),
                item -> item instanceof String text && !text.isEmpty(), 3000);
        check("Clicking inside popup selected a date (current value: " + value + ")",
                value instanceof String text && !text.isEmpty());

        BufferedImage closed = renderPanel();
        save(closed, "popup-3-closed.png");
        // Compare against the pre-open snapshot rather than the opened snapshot to verify no
        // visual residue remains after dismissal.
        double residue = differingRatio(before, closed, area);
        check(String.format("Popup region restored to pre-open state after dismissal (residue %.1f%%)",
                residue * 100), residue < 0.02);

        // Open the popup a second time. The host releases the popup shared-memory region when
        // hidden and allocates a new one on reopen, exercising popup buffer replacement.
        clickAt(day.x + day.width - 10, day.y + day.height / 2);
        PopupLayer again = awaitPopupPainted(5000);
        check("Reopening popup a second time on the same browser instance succeeds", again != null);
        if (again != null) {
            check("Second popup open allocated a distinct shared-memory file",
                    !again.frames().file().equals(popup.frames().file()));
            BufferedImage reopened = renderPanel();
            check("Second popup render matches the first open",
                    differingRatio(opened, reopened, area) < 0.05);
        }
        // Dismiss the popup so it does not obstruct subsequent checks.
        clickAt(880, 620);
        awaitEvent(BrowserEvent.PopupVisibilityChanged.class, event -> !event.visible(), 3000);
    }

    /**
     * Verifies {@code <select>} dropdown popups: opening, overlay composition, survival across
     * main-frame repaints, item selection, and clean dismissal.
     *
     * <p>On macOS, Chromium delegates {@code <select>} menus to a native {@code NSMenu} by default
     * ({@code popup_menu_helper_mac}), which requires a native {@code NSView} unavailable in
     * off-screen rendering. The engine patch {@code cef/0001-osr-mac-internal-select-popup.patch}
     * enables {@code should_disable_external_popups} for OSR browsers so Blink renders an internal
     * {@code WebPagePopup} through the same pipeline as the date picker.
     */
    private static void checkSelectPopup() throws Exception {
        Rectangle picker = rectOf("picker");
        BufferedImage before = renderPanel();
        int index = events.size();
        clickAt(picker.x + picker.width / 2, picker.y + picker.height / 2);
        boolean shown = awaitEventSince(index, BrowserEvent.PopupVisibilityChanged.class,
                BrowserEvent.PopupVisibilityChanged::visible, 5000) != null;
        check("<select> dropdown opens", shown);
        if (!shown) {
            blocked("Behavior after <select> dropdown opens",
                    "Dropdown did not open, so follow-up checks cannot run");
            return;
        }

        PopupLayer popup = awaitPopupPainted(5000);
        check("<select> dropdown produced a frame and reported bounds", popup != null);
        if (popup == null) {
            return;
        }
        BufferedImage opened = renderPanel();
        save(opened, "select-1-opened.png");
        Rectangle area = clip(popup.bounds(), opened);
        double appeared = differingRatio(before, opened, area);
        check(String.format("<select> dropdown region changed after opening (diff %.1f%%)",
                appeared * 100), appeared > 0.05);

        // Trigger a new main-view frame to verify the open <select> dropdown is not overwritten.
        long framesBefore = panel.framesDisplayed();
        js("document.getElementById('banner').style.background = '#c0392b'");
        waitUntil(() -> panel.framesDisplayed() > framesBefore + 1, 3000);
        BufferedImage afterRepaint = renderPanel();
        save(afterRepaint, "select-2-after-main-repaint.png");
        check("<select> dropdown remains visible after main frame update (not overwritten)",
                differingRatio(opened, afterRepaint, area) < 0.02);

        // Click the second option (the first row is the currently selected item).
        Rectangle bounds = popup.bounds();
        int rowHeight = Math.max(bounds.height / 4, 1);
        clickAt(bounds.x + bounds.width / 2, bounds.y + rowHeight + rowHeight / 2);
        boolean hidden = awaitEvent(BrowserEvent.PopupVisibilityChanged.class,
                event -> !event.visible(), 5000) != null;
        check("<select> dropdown dismissed after selection", hidden);
        Object value = waitForValue(() -> js("document.getElementById('picker').value"),
                item -> item instanceof String text && !"one".equals(text), 3000);
        check("Clicking <select> dropdown option updated its value (current value: " + value + ")",
                value instanceof String text && !"one".equals(text));

        BufferedImage closed = renderPanel();
        save(closed, "select-3-closed.png");
        // Compare the popup region against the pre-open snapshot (outside the banner area).
        double residue = differingRatio(before, closed, area);
        check(String.format("<select> region restored to pre-open state after dismissal (residue %.1f%%)",
                residue * 100), residue < 0.02);
        // Restore banner background so subsequent pixel checks see the original styling.
        js("document.getElementById('banner').style.background = ''");
    }

    // ---------------------------------------------------------------- 3. Mouse Cursor

    /**
     * Verifies cursor shape transitions across links, selectable text, and plain regions.
     *
     * <p>The sequence visits three distinct cursor shapes (hand, I-beam, default pointer) so each
     * move causes an actual cursor transition; <b>CEF suppresses {@code OnCursorChange} when the
     * cursor shape does not change</b>.
     */
    private static void checkCursor() throws Exception {
        checkCursorOver("link", CursorType.HAND, "Hand cursor over link");
        checkCursorOver("text", CursorType.IBEAM, "I-beam cursor over text");
        checkCursorOver("banner", CursorType.POINTER, "Arrow cursor over blank area");
    }

    private static void checkCursorOver(String elementId, CursorType expected, String what)
            throws Exception {
        Rectangle rect = rectOf(elementId);
        int index = events.size();
        browser.sendMouseMove(rect.x + rect.width / 2, rect.y + rect.height / 2, 0)
                .get(3, TimeUnit.SECONDS);
        CursorType actual = awaitCursorSince(index, 3000);
        check(what + " (received " + actual + ")", actual == expected);
    }

    // ---------------------------------------------------------------- 4. Navigation

    /** Verifies forward/back/reload navigation, history state flags, and title/address change events. */
    private static void checkNavigation() throws Exception {
        int index = events.size();
        browser.navigate(PageAssets.SECOND_URL).get(5, TimeUnit.SECONDS);
        waitForLoad(index, "second.html", 10000);

        check("Received TitleChanged event", awaitEventSince(index, BrowserEvent.TitleChanged.class,
                event -> event.title().contains("Second Page"), 5000) != null);
        check("Received AddressChanged event", awaitEventSince(index, BrowserEvent.AddressChanged.class,
                event -> event.url().endsWith("second.html"), 5000) != null);
        check("canGoBack() is true after navigation", waitUntil(browser::canGoBack, 3000));
        check("canGoForward() is false before going back", !browser.canGoForward());
        check("Browser.title() updated (current: " + browser.title() + ")",
                browser.title().contains("Second Page"));

        int backIndex = events.size();
        browser.goBack().get(5, TimeUnit.SECONDS);
        waitForLoad(backIndex, "index.html", 10000);
        check("goBack() returned to first page", waitUntil(() -> browser.url().endsWith("index.html"), 3000));
        check("canGoForward() is true after going back", waitUntil(browser::canGoForward, 3000));

        int forwardIndex = events.size();
        browser.goForward().get(5, TimeUnit.SECONDS);
        waitForLoad(forwardIndex, "second.html", 10000);
        check("goForward() returned to second page", waitUntil(() -> browser.url().endsWith("second.html"), 3000));

        int reloadIndex = events.size();
        browser.reload().get(5, TimeUnit.SECONDS);
        check("reload() triggered a new LoadFinished event",
                awaitEventSince(reloadIndex, BrowserEvent.LoadFinished.class,
                        event -> event.url().endsWith("second.html"), 10000) != null);

        // Return to the main fixture page for subsequent checks.
        int restoreIndex = events.size();
        browser.navigate(PageAssets.INDEX_URL).get(5, TimeUnit.SECONDS);
        waitForLoad(restoreIndex, "index.html", 10000);
        waitForFrames(2);
    }

    /** Verifies that navigating to an unresolvable host produces a {@code LoadFailed} event with an error code. */
    private static void checkLoadFailure() throws Exception {
        int index = events.size();
        browser.navigate("http://vlx-webview-does-not-exist.invalid/").get(5, TimeUnit.SECONDS);
        BrowserEvent.LoadFailed failed = awaitEventSince(index, BrowserEvent.LoadFailed.class,
                event -> true, 15000);
        check("Navigating to nonexistent domain produced LoadFailed event", failed != null);
        if (failed != null) {
            System.out.println("  Error code " + failed.errorCode() + " (" + failed.errorText() + ")");
            check("LoadFailed carries negative error code and failing URL",
                    failed.errorCode() < 0 && failed.url().contains("vlx-webview-does-not-exist"));
        }
        int restoreIndex = events.size();
        browser.navigate(PageAssets.INDEX_URL).get(5, TimeUnit.SECONDS);
        waitForLoad(restoreIndex, "index.html", 10000);
        waitForFrames(2);
    }

    // ---------------------------------------------------------------- 5. Context Menu

    /** Verifies context menu parameters when right-clicking a link, an image, and selected text. */
    private static void checkContextMenu() throws Exception {
        ContextMenuParams onLink = rightClickOn("link");
        check("Right-click on link reports link URL (" + text(onLink == null ? "" : onLink.linkUrl()) + ")",
                onLink != null && onLink.isLink() && onLink.linkUrl().endsWith("second.html"));

        ContextMenuParams onImage = rightClickOn("pic");
        check("Right-click on image identifies media type IMAGE",
                onImage != null && onImage.isMedia() && onImage.hasImage()
                        && onImage.mediaType() == ContextMenuParams.MediaType.IMAGE
                        && onImage.sourceUrl().endsWith("dot.png"));

        js("window.__vlxSelect('text')");
        Thread.sleep(200);
        ContextMenuParams onSelection = rightClickOn("text");
        check("Right-click on selected text reports selection ("
                        + text(onSelection == null ? "" : onSelection.selectionText()) + ")",
                onSelection != null && onSelection.hasSelection()
                        && onSelection.selectionText().contains("\u53ef\u4ee5\u9009\u4e2d"));
    }

    private static ContextMenuParams rightClickOn(String elementId) throws Exception {
        Rectangle rect = rectOf(elementId);
        int index = events.size();
        int x = rect.x + rect.width / 2;
        int y = rect.y + rect.height / 2;
        browser.sendMouseMove(x, y, 0).get(3, TimeUnit.SECONDS);
        browser.sendMousePress(x, y, MouseButton.RIGHT, 1, 0).get(3, TimeUnit.SECONDS);
        browser.sendMouseRelease(x, y, MouseButton.RIGHT, 1, 0).get(3, TimeUnit.SECONDS);
        BrowserEvent.ContextMenuRequested requested = awaitEventSince(index,
                BrowserEvent.ContextMenuRequested.class, event -> true, 5000);
        return requested == null ? null : requested.params();
    }

    // ---------------------------------------------------------------- 6. Target=_blank Links

    /** Verifies clicking a {@code target="_blank"} link triggers {@code OpenUrlRequested} and navigates. */
    private static void checkTargetBlank() throws Exception {
        Rectangle rect = rectOf("blank");
        int index = events.size();
        clickAt(rect.x + rect.width / 2, rect.y + rect.height / 2);

        BrowserEvent.OpenUrlRequested requested = awaitEventSince(index,
                BrowserEvent.OpenUrlRequested.class, event -> true, 8000);
        check("Clicking target=_blank link emitted OpenUrlRequested", requested != null);
        if (requested != null) {
            check("Request carries target URL and navigated in current browser under default policy",
                    requested.url().endsWith("second.html") && requested.navigated());
        }
        check("Browser navigated to second page",
                waitUntil(() -> browser.url().endsWith("second.html"), 8000));

        int restoreIndex = events.size();
        browser.navigate(PageAssets.INDEX_URL).get(5, TimeUnit.SECONDS);
        waitForLoad(restoreIndex, "index.html", 10000);
        waitForFrames(2);
    }

    // ---------------------------------------------------------------- 7. File Dialog

    /**
     * Verifies {@code <input type="file">} round-trip file selection.
     *
     * <p>Disables {@code BrowserPanel}'s built-in system dialog so the acceptance runner can answer
     * programmatically without blocking on manual user interaction, verifying the end-to-end
     * page-to-Java-to-page file chooser pipeline (including UTF-8 filenames).
     */
    private static void checkFileDialog() throws Exception {
        Path sample = WORK_DIR.resolve("\u62d6\u653e\u4e0e\u4e0a\u4f20\u6d4b\u8bd5.txt");
        Files.writeString(sample, "vlx-webview page acceptance\n");

        CompletableFuture<FileDialogRequest> asked = new CompletableFuture<>();
        panel.setFileDialogEnabled(false);
        browser.addListener(event -> {
            if (event instanceof BrowserEvent.FileDialogRequested requested) {
                asked.complete(requested.request());
            }
        });

        Rectangle rect = rectOf("file");
        // Click the button on the left side of the file input rather than the status label.
        clickAt(rect.x + 20, rect.y + rect.height / 2);

        FileDialogRequest request;
        try {
            request = asked.get(8, TimeUnit.SECONDS);
        } catch (Exception e) {
            check("Clicking <input type=file> emitted FileDialogRequested", false);
            return;
        }
        check("Clicking <input type=file> emitted FileDialogRequested", true);
        System.out.println("  Mode " + request.mode() + ", filters " + request.filters());
        check("File dialog mode is OPEN", request.mode() == FileDialogRequest.Mode.OPEN);
        check("Input accept attribute forwarded in filters",
                request.filters().stream().anyMatch(filter -> filter.pattern().contains("txt")
                        || filter.pattern().contains("text")));

        browser.completeFileDialog(request.dialogId(), List.of(sample)).get(5, TimeUnit.SECONDS);
        Object name = waitForValue(() -> js("(document.getElementById('file').files[0] || {}).name || ''"),
                value -> value instanceof String s && !s.isEmpty(), 5000);
        check("Selected file delivered to page (page read: " + name + ")",
                sample.getFileName().toString().equals(name));
    }

    // ---------------------------------------------------------------- 8. File Drag and Drop

    /**
     * Verifies external file drag-and-drop into the page over the host protocol.
     *
     * <p>Exercises the four-step protocol sequence ({@code dragEnter}, {@code dragOver},
     * {@code dragDrop}) twice consecutively to confirm drag session state resets cleanly.
     */
    private static void checkFileDrop() throws Exception {
        Path sample = WORK_DIR.resolve("\u62d6\u653e\u4e0e\u4e0a\u4f20\u6d4b\u8bd5.txt");
        check("Dropped file received by page", dropOnce(sample));
        // Perform a second drop to ensure the previous drag session terminated cleanly.
        js("window.__vlxDrop = null");
        check("Consecutive second file drop on the same instance succeeds", dropOnce(sample));
    }

    /** Executes a complete enter -> over -> drop sequence and checks whether the page received the file. */
    private static boolean dropOnce(Path sample) throws Exception {
        Rectangle rect = rectOf("drop");
        int x = rect.x + rect.width / 2;
        int y = rect.y + rect.height / 2;

        // Move the pointer onto the drop target first so Chromium hit-testing resolves the target div.
        browser.sendMouseMove(x, y, 0).get(5, TimeUnit.SECONDS);
        browser.dragEnter(List.of(sample), x, y, 0, DragOperations.EVERY).get(5, TimeUnit.SECONDS);
        Thread.sleep(150);
        browser.dragOver(x, y, 0, DragOperations.EVERY).get(5, TimeUnit.SECONDS);
        Thread.sleep(150);
        // Nudge by 2 pixels and send a second dragOver so the page's dragover preventDefault()
        // takes effect before dragDrop arrives.
        browser.dragOver(x, y + 2, 0, DragOperations.EVERY).get(5, TimeUnit.SECONDS);
        Thread.sleep(150);
        browser.dragDrop(x, y, 0).get(5, TimeUnit.SECONDS);

        Object dropped = waitForValue(() -> js("window.__vlxDrop || ''"),
                value -> value instanceof String s && !s.isEmpty(), 5000);
        System.out.println("  Page received dropped file: " + dropped);
        return sample.getFileName().toString().equals(dropped);
    }

    // ---------------------------------------------------------------- Helpers

    private static void openWindow(JFrame frame) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            panel = new BrowserPanel(browser);
            frame.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
            frame.setContentPane(panel);
            frame.pack();
            DemoScreen.place(frame);
            frame.setVisible(true);
            panel.requestFocusInWindow();
            panel.start();
        });
    }

    /** Renders the Swing panel into an off-screen image via {@code paint}, including any popup overlay. */
    private static BufferedImage renderPanel() throws Exception {
        BufferedImage[] holder = new BufferedImage[1];
        SwingUtilities.invokeAndWait(() -> {
            BufferedImage image = new BufferedImage(Math.max(1, panel.getWidth()),
                    Math.max(1, panel.getHeight()), BufferedImage.TYPE_INT_RGB);
            var graphics = image.createGraphics();
            panel.paint(graphics);
            graphics.dispose();
            holder[0] = image;
        });
        return holder[0];
    }

    /** Fraction of pixels within {@code area} that differ between {@code a} and {@code b}. */
    private static double differingRatio(BufferedImage a, BufferedImage b, Rectangle area) {
        if (area.width <= 0 || area.height <= 0) {
            return 0;
        }
        long different = 0;
        for (int y = area.y; y < area.y + area.height; y++) {
            for (int x = area.x; x < area.x + area.width; x++) {
                if (a.getRGB(x, y) != b.getRGB(x, y)) {
                    different++;
                }
            }
        }
        return (double) different / ((long) area.width * area.height);
    }

    /** Clips {@code rect} to the bounds of {@code image} to prevent out-of-bounds pixel reads. */
    private static Rectangle clip(Rectangle rect, BufferedImage image) {
        return rect.intersection(new Rectangle(0, 0, image.getWidth(), image.getHeight()));
    }

    private static void save(BufferedImage image, String name) {
        try {
            ImageIO.write(image, "png", WORK_DIR.resolve(name).toFile());
        } catch (Exception e) {
            System.err.println("Failed to save screenshot " + name + ": " + e);
        }
    }

    private static void clickAt(int x, int y) throws Exception {
        browser.sendMouseMove(x, y, 0).get(3, TimeUnit.SECONDS);
        browser.sendMousePress(x, y, MouseButton.LEFT, 1, 0).get(3, TimeUnit.SECONDS);
        browser.sendMouseRelease(x, y, MouseButton.LEFT, 1, 0).get(3, TimeUnit.SECONDS);
    }

    private static Rectangle rectOf(String elementId) throws Exception {
        Object raw = js("window.__vlxRect('" + elementId + "')");
        String[] parts = String.valueOf(raw).split(",");
        return new Rectangle(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]),
                Integer.parseInt(parts[2]), Integer.parseInt(parts[3]));
    }

    private static Object js(String code) throws Exception {
        return browser.executeJavaScript(code).get(10, TimeUnit.SECONDS);
    }

    private static void waitForFrames(long count) {
        long start = panel.framesDisplayed();
        waitUntil(() -> panel.framesDisplayed() >= start + count, 5000);
    }

    private static void waitForLoad(int eventIndex, String urlSuffix, long timeoutMillis)
            throws java.util.concurrent.TimeoutException {
        if (awaitEventSince(eventIndex, BrowserEvent.LoadFinished.class,
                event -> event.url().endsWith(urlSuffix), timeoutMillis) == null) {
            throw new java.util.concurrent.TimeoutException("Timed out waiting for navigation load: " + urlSuffix);
        }
    }

    /** Finds the first event at or after {@code index} matching {@code predicate}, or {@code null} on timeout. */
    private static <T extends BrowserEvent> T awaitEventSince(int index,
                                                              Class<T> type,
                                                              Predicate<T> predicate,
                                                              long timeoutMillis) {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            for (int i = index; i < events.size(); i++) {
                BrowserEvent event = events.get(i);
                if (type.isInstance(event) && predicate.test(type.cast(event))) {
                    return type.cast(event);
                }
            }
            sleep(30);
        }
        return null;
    }

    private static <T extends BrowserEvent> T awaitEvent(Class<T> type,
                                                         Predicate<T> predicate,
                                                         long timeoutMillis) {
        return awaitEventSince(0, type, predicate, timeoutMillis);
    }

    /** Returns the latest cursor shape observed at or after {@code index}. */
    private static CursorType awaitCursorSince(int index, long timeoutMillis) {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        CursorType last = null;
        while (System.currentTimeMillis() < deadline) {
            for (int i = index; i < events.size(); i++) {
                if (events.get(i) instanceof BrowserEvent.CursorChanged changed) {
                    last = changed.cursor();
                }
            }
            if (last != null) {
                // Cursor updates may fire in quick succession (e.g., default then target cursor);
                // wait briefly and take the final settled shape.
                sleep(150);
                for (int i = index; i < events.size(); i++) {
                    if (events.get(i) instanceof BrowserEvent.CursorChanged changed) {
                        last = changed.cursor();
                    }
                }
                return last;
            }
            sleep(30);
        }
        return null;
    }

    /** Waits until the popup is marked visible, has bounds, and has produced at least one frame. */
    private static PopupLayer awaitPopupPainted(long timeoutMillis) {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            PopupLayer popup = browser.popup();
            if (popup.readyToPaint() && popup.frames().hostSequence() > 0) {
                sleep(150);   // Allow the Swing poll timer to copy and paint the popup frame
                return browser.popup();
            }
            sleep(30);
        }
        return null;
    }

    private static boolean waitUntil(java.util.function.BooleanSupplier condition, long timeoutMillis) {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            sleep(30);
        }
        return condition.getAsBoolean();
    }

    private static Object waitForValue(ThrowingSupplier supplier,
                                       Predicate<Object> accept,
                                       long timeoutMillis) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        Object value = null;
        while (System.currentTimeMillis() < deadline) {
            value = supplier.get();
            if (accept.test(value)) {
                return value;
            }
            sleep(60);
        }
        return value;
    }

    private interface ThrowingSupplier {
        Object get() throws Exception;
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String text(String value) {
        return value.length() > 40 ? value.substring(0, 40) + "..." : value;
    }

    /** Records an item blocked by an external limitation separately from test failures. */
    private static void blocked(String what, String why) {
        System.out.println("[BLOCKED] " + what);
        System.out.println("          " + why);
        blockedItems.add(what + " -- " + why);
    }

    private static void check(String what, boolean ok) {
        System.out.println((ok ? "[PASS] " : "[FAIL] ") + what);
        if (!ok) {
            failures.add(what);
        }
    }
}
