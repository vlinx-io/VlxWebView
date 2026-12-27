package io.vlinx.webview.swt.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.Engine;
import io.vlinx.webview.RenderingMode;
import io.vlinx.webview.swt.BrowserView;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Monitor;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;

/**
 * Windowed-mode ({@code HARDWARE_ACCELERATED}) SWT acceptance suite for Windows, Linux (X11), and macOS.
 *
 * <p>Automated checks verify that the engine and browser run in windowed mode, the page viewport
 * tracks the view size and window resizes, detaching and reattaching a view preserves page state
 * and resizes to fill the new view, and keyboard focus transfers cleanly between SWT controls and
 * the web page. Pass {@code --interactive} to keep the window open after automated checks for
 * manual input, IME, and scrolling tests.
 *
 * <p>Specify the host executable via system property {@code vlxwebview.host}.
 */
public final class SwtWindowedAcceptance {
    private static final String PAGE = """
            <!doctype html><html lang="en"><head><meta charset="utf-8"><title>Windowed Mode Acceptance</title>
            <style>body{font-family:"Segoe UI","Microsoft YaHei",sans-serif;margin:24px;background:#0f172a;color:#e2e8f0}
            input,textarea,select{font-size:16px;padding:6px;margin:6px 0;width:420px}.tall{height:2400px;background:#1e293b}</style>
            </head><body><h2>Windowed Mode Acceptance</h2>
            <p>Try clicking, typing, IME, scrolling, resizing, dropdowns, context menus, and switching focus.</p>
            <input id="text" placeholder="Type here"><br><textarea rows="3"></textarea><br>
            <select><option>Option 1</option><option>Option 2</option></select>
            <p>Viewport: <span id="size"></span></p><div class="tall">Scroll down</div>
            <script>const s=()=>document.getElementById('size').textContent=innerWidth+' x '+innerHeight+' @'+devicePixelRatio;
            addEventListener('resize',s);s();</script></body></html>
            """;

    private static int failures;

    public static void main(String[] args) throws Exception {
        boolean interactive = java.util.Arrays.asList(args).contains("--interactive");
        Path page = Files.createTempFile("vlx-windowed-", ".html");
        Files.writeString(page, PAGE);

        Display display = new Display();
        Shell shell = new Shell(display);
        shell.setText("Windowed Mode Acceptance (SWT)");
        shell.setLayout(new GridLayout(1, false));
        Text text = new Text(shell, SWT.BORDER);
        text.setText("SWT input: click here, then click the web page to verify focus switching");
        text.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
        Composite holder = new Composite(shell, SWT.NONE);
        holder.setLayout(new org.eclipse.swt.layout.FillLayout());
        holder.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        shell.setSize(1000, 700);
        placeOnSecondaryMonitor(display, shell);
        shell.open();

        Engine engine = Engine.newInstance(RenderingMode.HARDWARE_ACCELERATED);
        Browser browser = engine.newBrowser();
        check("engine and browser are windowed", engine.options().renderingMode() == RenderingMode.HARDWARE_ACCELERATED
                && browser.renderingMode() == RenderingMode.HARDWARE_ACCELERATED);
        BrowserView[] view = {BrowserView.newInstance(holder, browser)};
        holder.layout();
        // Await navigation on a background thread while keeping the SWT UI event loop responsive.
        CompletableFuture<Void> loaded = CompletableFuture.runAsync(
                () -> browser.navigation().loadUrlAndWait(page.toUri().toString()));
        pump(display, loaded::isDone);
        check("page loaded", loaded.isDone() && !loaded.isCompletedExceptionally());

        check("viewport fills the view", waitFor(display, () -> viewportMatches(browser, view[0])));
        if (MAC) {
            check("macOS: the layer shows GPU frames the size of the view",
                    waitFor(display, () -> layerMatches(view[0])));
            System.out.println("  layer " + layerStats(view[0]));
            // Top margin background is #0f172a and the lower .tall block is #1e293b, verifying content and orientation.
            double zoom = view[0].getMonitor().getZoom() / 100.0;
            long top = layer(view[0]).sample((int) (8 * zoom), (int) (8 * zoom)) & 0xffffff;
            long bottom = layer(view[0]).sample((int) (60 * zoom), (int) ((view[0].getSize().y - 30) * zoom)) & 0xffffff;
            check("macOS: the frame on the layer is the page, right way up (top " + Long.toHexString(top)
                    + ", bottom " + Long.toHexString(bottom) + ")", top == 0x0f172a && bottom == 0x1e293b);
        }
        if (MAC) {
            // A <select> dropdown renders on a separate popup layer that appears when opened and hides when dismissed.
            String[] at = String.valueOf(evaluate(display, browser, "(() => { const r = document.querySelector('select')"
                    + ".getBoundingClientRect(); return Math.round(r.x + 20) + ',' + Math.round(r.y + r.height / 2); })()")).split(",");
            int sx = Integer.parseInt(at[0]), sy = Integer.parseInt(at[1]);
            browser.sendMousePress(sx, sy, io.vlinx.webview.MouseButton.LEFT, 1, 0);
            browser.sendMouseRelease(sx, sy, io.vlinx.webview.MouseButton.LEFT, 1, 0);
            check("macOS: an open <select> list shows on the popup layer",
                    waitFor(display, () -> layerStats(view[0]).popupVisible() && layerStats(view[0]).popupFrames() > 0));
            browser.sendMousePress(700, 40, io.vlinx.webview.MouseButton.LEFT, 1, 0);
            browser.sendMouseRelease(700, 40, io.vlinx.webview.MouseButton.LEFT, 1, 0);
            check("macOS: closing the list hides the popup layer", waitFor(display, () -> !layerStats(view[0]).popupVisible()));
        }

        shell.setSize(1200, 800);
        check("viewport follows a window resize", waitFor(display, () -> viewportMatches(browser, view[0])));

        evaluate(display, browser, "window.vlxMarker = 'kept'");
        view[0].dispose();
        view[0] = BrowserView.newInstance(holder, browser);
        holder.layout();
        check("detach and attach again: page state kept, viewport fills the new view",
                waitFor(display, () -> "kept".equals(evaluate(display, browser, "window.vlxMarker"))
                        && viewportMatches(browser, view[0])));

        // On macOS, if the window cannot become active (screen locked or app backgrounded), skip focus checks.
        shell.forceActive();
        pump(display, () -> false, 500);
        boolean focusable = !MAC || display.getActiveShell() == shell;
        if (!focusable) {
            for (String name : new String[] {"focus reaches the page", "a click on the page input takes typing",
                    "a click back on the SWT text takes typing away from the page", "a second click on the page takes typing again"}) {
                System.out.println("SKIP " + name + " (window is not active: screen locked or application in background)");
            }
        }
        if (focusable) {
        view[0].setFocus();
        check("focus reaches the page", waitFor(display, () -> Boolean.TRUE.equals(evaluate(display, browser, "document.hasFocus()"))));

        // OS-level simulated clicks and keystrokes switching focus back and forth between the SWT Text and web page.
        // On Linux, GTK cannot observe focus entering Chromium's X11 child window without widget/host coordination.
        evaluate(display, browser, "document.getElementById('text').value = ''");
        clickPage(display, browser, view[0]);
        type(display, "ab");
        check("a click on the page input takes typing",
                waitFor(display, () -> "ab".equals(evaluate(display, browser, "document.getElementById('text').value"))));
        text.setText("");
        click(display, text.toDisplay(20, text.getSize().y / 2));
        type(display, "cd");
        check("a click back on the SWT text takes typing away from the page",
                waitFor(display, () -> "cd".equals(text.getText()))
                        && "ab".equals(evaluate(display, browser, "document.getElementById('text').value")));
        clickPage(display, browser, view[0]);
        type(display, "e");
        check("a second click on the page takes typing again",
                waitFor(display, () -> "abe".equals(evaluate(display, browser, "document.getElementById('text').value")))
                        && "cd".equals(text.getText()));
        }

        // Closing a windowed browser must only close that browser, without sending WM_CLOSE to the Java top-level window or parking window.
        Shell second = new Shell(display);
        second.setText("Second Window");
        second.setLayout(new org.eclipse.swt.layout.FillLayout());
        second.setSize(500, 400);
        second.open();
        Browser attached = engine.newBrowser();
        BrowserView.newInstance(second, attached);
        second.layout();
        pump(display, () -> false, 1000);
        attached.close();
        check("closing an attached windowed browser leaves its window open",
                waitFor(display, attached::isClosed) && !second.isDisposed() && !shell.isDisposed());
        second.dispose();

        Browser parked = engine.newBrowser();
        parked.close();
        Browser later = engine.newBrowser();
        BrowserView laterView = BrowserView.newInstance(holder, later);
        view[0].dispose();
        holder.layout();
        CompletableFuture<Void> laterLoaded = CompletableFuture.runAsync(
                () -> later.navigation().loadUrlAndWait(page.toUri().toString()));
        pump(display, laterLoaded::isDone);
        check("after closing a parked windowed browser, a new one still attaches and fills its view",
                parked.isClosed() && waitFor(display, () -> viewportMatches(later, laterView)));
        check("the first browser keeps working", "kept".equals(evaluate(display, browser, "window.vlxMarker")));

        System.out.println(failures == 0 ? "ALL PASS" : failures + " FAILED");
        if (interactive) {
            while (!shell.isDisposed()) {
                if (!display.readAndDispatch()) display.sleep();
            }
        }
        engine.close();
        display.dispose();
        Files.deleteIfExists(page);
        System.exit(failures == 0 ? 0 : 1);
    }

    private static final boolean MAC = "cocoa".equals(SWT.getPlatform());

    /** Returns the macOS windowed-mode surface layer attached to BrowserView's child canvas. */
    private static io.vlinx.webview.MacSurfaceLayer layer(BrowserView view) {
        for (org.eclipse.swt.widgets.Control child : view.getChildren()) {
            if (child.getData(io.vlinx.webview.MacSurfaceLayer.class.getName()) instanceof io.vlinx.webview.MacSurfaceLayer layer) {
                return layer;
            }
        }
        return null;
    }

    private static io.vlinx.webview.MacSurfaceLayer.Stats layerStats(BrowserView view) {
        io.vlinx.webview.MacSurfaceLayer layer = layer(view);
        return layer == null ? null : layer.stats();
    }

    /** Verifies at least one frame arrived and its physical size matches logical view size * monitor scale (within rounding tolerance). */
    private static boolean layerMatches(BrowserView view) {
        io.vlinx.webview.MacSurfaceLayer.Stats stats = layerStats(view);
        if (stats == null || stats.frames() == 0) return false;
        double zoom = view.getMonitor().getZoom() / 100.0;
        return Math.abs(stats.width() - view.getSize().x * zoom) <= 2 && Math.abs(stats.height() - view.getSize().y * zoom) <= 2;
    }

    private static boolean viewportMatches(Browser browser, BrowserView view) {
        Object width = evaluate(view.getDisplay(), browser, "innerWidth");
        var size = view.getSize();
        // Both viewport innerWidth and SWT control size are in logical pixels (allow +/-1 for rounding).
        return width instanceof Number number && Math.abs(number.intValue() - size.x) <= 1;
    }

    /** Clicks near the right end of the page text input so the caret lands after existing text. */
    private static void clickPage(Display display, Browser browser, BrowserView view) {
        Object rect = evaluate(display, browser,
                "(() => { const r = document.getElementById('text').getBoundingClientRect(); return Math.round(r.right - 12) + ',' + Math.round(r.y + r.height / 2); })()");
        String[] xy = String.valueOf(rect).split(",");
        click(display, view.toDisplay(Integer.parseInt(xy[0]), Integer.parseInt(xy[1])));
    }

    /**
     * OS-level mouse click via AWT {@link java.awt.Robot} (XTest on Linux, SendInput on Windows),
     * letting the window manager route the click to the underlying native window. SWT's
     * {@code Display.post} on GTK only enqueues into GTK's own event queue and never reaches
     * Chromium's X11 child window. Assumes 100% display scale on Linux/Windows test hosts.
     */
    private static void click(Display display, org.eclipse.swt.graphics.Point at) {
        java.awt.Robot robot = robot();
        robot.mouseMove(at.x, at.y);
        pump(display, () -> false, 100);
        robot.mousePress(java.awt.event.InputEvent.BUTTON1_DOWN_MASK);
        pump(display, () -> false, 50);
        robot.mouseRelease(java.awt.event.InputEvent.BUTTON1_DOWN_MASK);
        pump(display, () -> false, 400);
    }

    /** OS-level keystrokes for lowercase ASCII letters. */
    private static void type(Display display, String keys) {
        java.awt.Robot robot = robot();
        for (char c : keys.toCharArray()) {
            int code = java.awt.event.KeyEvent.getExtendedKeyCodeForChar(c);
            robot.keyPress(code);
            pump(display, () -> false, 30);
            robot.keyRelease(code);
            pump(display, () -> false, 30);
        }
        pump(display, () -> false, 300);
    }

    private static java.awt.Robot robot;

    private static java.awt.Robot robot() {
        if (robot == null) {
            try {
                robot = new java.awt.Robot();
            } catch (java.awt.AWTException error) {
                throw new IllegalStateException("System-level input simulation (AWT Robot) unavailable", error);
            }
        }
        return robot;
    }

    private static Object evaluate(Display display, Browser browser, String code) {
        CompletableFuture<Object> result = browser.executeJavaScript(code);
        pump(display, result::isDone);
        return result.getNow(null);
    }

    /** Waits up to 10 seconds for {@code condition} while pumping UI events required for cross-process window operations. */
    private static boolean waitFor(Display display, BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) return true;
            pump(display, () -> false, 100);
        }
        return condition.getAsBoolean();
    }

    private static void pump(Display display, BooleanSupplier done) {
        pump(display, done, 30_000);
    }

    private static void pump(Display display, BooleanSupplier done, long millis) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
        while (!done.getAsBoolean() && System.nanoTime() < deadline) {
            if (!display.readAndDispatch()) {
                try {
                    Thread.sleep(5);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    private static void check(String name, boolean accepted) {
        if (!accepted) failures++;
        System.out.println((accepted ? "PASS " : "FAIL ") + name);
    }

    /** Places the shell on a secondary monitor if available, otherwise on the primary monitor. */
    private static void placeOnSecondaryMonitor(Display display, Shell shell) {
        Monitor target = display.getPrimaryMonitor();
        for (Monitor monitor : display.getMonitors()) {
            if (!monitor.equals(display.getPrimaryMonitor())) {
                target = monitor;
                break;
            }
        }
        var bounds = target.getBounds();
        var size = shell.getSize();
        shell.setLocation(bounds.x + (bounds.width - size.x) / 2, bounds.y + (bounds.height - size.y) / 2);
    }
}
