package io.vlinx.webview.swt.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.swt.BrowserView;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;

/** Public Composite client, single hints, actual rendering and child disposal. */
public final class PublicViewAcceptance {
    private static int checks, failures;
    private static Display display;
    private static BrowserView view;

    public static void main(String[] args) throws Exception {
        display = new Display();
        Shell shell = new Shell(display);
        Browser browser = null;
        try {
            shell.setText("SWT public BrowserView"); shell.setLayout(new FillLayout());
            Canvas initial = new Canvas(shell, SWT.NONE);
            shell.setSize(360, 260); shell.open();
            boolean initialRequest = initial.setFocus();
            boolean initialFocused = await(() -> display.getActiveShell() == shell
                    && display.getFocusControl() == initial);
            focusState("before-browser", shell, initial, initialRequest);
            if (!initialFocused) throw new IllegalStateException("Real SWT window focus before Browser launch was not established");
            Path page = Path.of(System.getProperty("user.home"), "public-view.html");
            Files.writeString(page, "<!doctype html><style>body{margin:0;background:#123456}</style>");
            CompletableFuture<Void> loaded = new CompletableFuture<>();
            browser = Browser.launch(BrowserOptions.builder().hostExecutable(BrowserOptions.defaultHostExecutable())
                    .url(page.toUri().toString()).size(360, 220).deviceScaleFactor(1)
                    .listener(event -> { if (event instanceof BrowserEvent.LoadFinished) loaded.complete(null); }).build());
            loaded.get(20, TimeUnit.SECONDS);
            while (display.readAndDispatch()) { }
            focusState("after-browser-load", shell, initial, false);
            initial.dispose();
            view = BrowserView.newInstance(shell, browser);
            Composite composite = view;
            shell.layout();
            check("factory retains actual Browser and Composite parent", view.getBrowser() == browser && composite.getParent() == shell);
            view.setSize(340, 210);
            // Same as 9.5.0: computeSize answers the last size given to setSize/setBounds and ignores the hints.
            check("computeSize answers the last setSize", view.computeSize(SWT.DEFAULT, SWT.DEFAULT, false).equals(new Point(340, 210))
                    && view.computeSize(701, 509, false).equals(new Point(340, 210)));
            check("setSize lays out the drawing child", view.getChildren()[0].getBounds().equals(view.getClientArea()));
            view.setBounds(0, 0, 330, 200);
            check("integer setBounds lays out the drawing child", view.getChildren()[0].getBounds().equals(view.getClientArea()));
            view.setBounds(new Rectangle(0, 0, 320, 190));
            check("Rectangle setBounds lays out the drawing child", view.getChildren()[0].getBounds().equals(view.getClientArea()));
            check("factory displays actual Browser frame color", await(PublicViewAcceptance::hasPageColor));
            boolean focusRequested = view.setFocus();
            check("public focus reaches a real control in the Composite", await(() -> {
                var focus = display.getFocusControl();
                return focus != null && (focus == view || focus.getParent() == view);
            }));
            focusState("after-public-focus", shell, view.getChildren()[0], focusRequested);
            var drag = view.dragAndDrop();
            check("DnD defaults enable both controls", drag.isEnabled() && drag.isExternalDragEnabled());
            drag.disableExternalDrag();
            check("external disable preserves total DnD", drag.isEnabled() && !drag.isExternalDragEnabled());
            drag.disable(); drag.enableExternalDrag();
            check("external enable preserves disabled total DnD", !drag.isEnabled() && drag.isExternalDragEnabled());
            drag.enable();
            view.setEnabled(false);
            check("public view disables its input child", !view.isEnabled() && !view.getChildren()[0].isEnabled());
            view.setEnabled(true); view.setVisible(false);
            check("public view hides its input child", !view.isVisible() && !view.getChildren()[0].isVisible());
            view.setVisible(true);
            var child = view.getChildren()[0];
            view.dispose();
            check("Composite disposal releases its drawing child without closing Browser", child.isDisposed() && browser.isAlive());
        } catch (Throwable error) { error.printStackTrace(); failures++; }
        finally {
            if (view != null && !view.isDisposed()) view.dispose();
            if (browser != null) browser.close();
            if (!shell.isDisposed()) shell.dispose();
            display.dispose();
        }
        System.out.println("CHECKS=" + checks + " FAILURES=" + failures);
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void focusState(String phase, Shell shell, org.eclipse.swt.widgets.Control expected,
                                   boolean requestAccepted) {
        var actual = display.getFocusControl();
        System.out.println("FOCUS phase=" + phase + " activeShell=" + (display.getActiveShell() == shell)
                + " shellVisible=" + shell.isVisible() + " expectedVisible=" + expected.isVisible()
                + " actualExpected=" + (actual == expected) + " requestAccepted=" + requestAccepted
                + " actualClass=" + (actual == null ? "null" : actual.getClass().getName()));
    }

    private static boolean hasPageColor() {
        var child = view.getChildren()[0];
        Image image = new Image(display, child.getSize().x, child.getSize().y);
        GC gc = new GC(child);
        try {
            gc.copyArea(image, 0, 0);
            var data = image.getImageData();
            var color = data.palette.getRGB(data.getPixel(data.width / 2, data.height / 2));
            return color.red == 0x12 && color.green == 0x34 && color.blue == 0x56;
        } finally { gc.dispose(); image.dispose(); }
    }
    private static boolean await(Callable<Boolean> action) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        do {
            while (display.readAndDispatch()) { }
            if (action.call()) return true;
            Thread.sleep(25);
        } while (System.nanoTime() < end);
        return false;
    }
    private static void check(String description, boolean passed) {
        checks++; System.out.println((passed ? "[PASS] " : "[FAIL] ") + description); if (!passed) failures++;
    }
}
