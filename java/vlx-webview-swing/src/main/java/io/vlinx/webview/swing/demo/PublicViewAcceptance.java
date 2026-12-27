package io.vlinx.webview.swing.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.swing.BrowserView;
import java.awt.Component;
import java.awt.Desktop;
import java.awt.Graphics2D;
import java.awt.KeyboardFocusManager;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;

/** Public factory, real focus/layout/frame and view resource lifetime; no OS input. */
public final class PublicViewAcceptance {
    private static int checks, failures;
    private static JFrame window;
    private static BrowserView view;

    public static void main(String[] args) throws Exception {
        Browser browser = null;
        try {
            JPanel anchor = onEdt(() -> {
                JPanel panel = new JPanel();
                panel.setFocusable(true);
                window = new JFrame("Swing public BrowserView");
                window.setContentPane(panel);
                window.setSize(360, 260);
                window.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
                window.setVisible(true);
                foreground();
                panel.requestFocusInWindow();
                return panel;
            });
            if (!await(() -> onEdt(() -> window.isFocused() && anchor.isFocusOwner())))
                throw new IllegalStateException("Real AWT window focus before Browser is required");
            Path page = Path.of(System.getProperty("user.home"), "public-view.html");
            Files.writeString(page, "<!doctype html><style>body{margin:0;background:#123456}</style>");
            CompletableFuture<Void> loaded = new CompletableFuture<>();
            browser = Browser.launch(BrowserOptions.builder().hostExecutable(BrowserOptions.defaultHostExecutable())
                    .url(page.toUri().toString()).size(360, 220).deviceScaleFactor(1)
                    .listener(event -> { if (event instanceof BrowserEvent.LoadFinished) loaded.complete(null); }).build());
            loaded.get(20, TimeUnit.SECONDS);
            Browser actual = browser;
            onEdt(() -> {
                view = BrowserView.newInstance(actual);
                JComponent component = view; // Client compiles against the public parent.
                check("factory retains the actual Browser", view.getBrowser() == actual);
                window.setContentPane(component);
                window.validate();
                foreground();
                view.requestFocus();
                return null;
            });
            check("view is showing with a laid out rendering child", onEdt(() -> view.isShowing()
                    && view.getComponent(0).getBounds().equals(new java.awt.Rectangle(0, 0, view.getWidth(), view.getHeight()))));
            check("factory starts displaying real Browser frames", await(() -> onEdt(PublicViewAcceptance::hasPageColor)));
            onEdt(() -> { view.requestFocus(false); view.requestFocusInWindow(); return null; });
            check("public focus methods reach a real focus owner in the view", await(() -> onEdt(() -> {
                Component owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
                return window.isFocused() && owner != null && SwingUtilities.isDescendingFrom(owner, view);
            })));
            onEdt(() -> {
                var drag = view.dragAndDrop();
                check("DnD defaults enable both independent controls", drag.isEnabled() && drag.isExternalDragEnabled());
                drag.disableExternalDrag();
                check("external disable preserves the total flag and deactivates the native target",
                        drag.isEnabled() && !drag.isExternalDragEnabled() && !view.getComponent(0).getDropTarget().isActive());
                drag.disable(); drag.enableExternalDrag();
                check("external enable cannot bypass disabled total DnD",
                        !drag.isEnabled() && drag.isExternalDragEnabled() && !view.getComponent(0).getDropTarget().isActive());
                drag.enable();
                check("reenabling both controls restores the target", view.getComponent(0).getDropTarget().isActive());
                view.setEnabled(false);
                check("disabled public view disables its input child", !view.isEnabled() && !view.getComponent(0).isEnabled());
                view.setEnabled(true);
                view.setVisible(false);
                check("hidden public view hides its input child", !view.isShowing() && !view.getComponent(0).isVisible());
                view.setVisible(true);
                check("view can be shown and enabled again", view.isShowing() && view.getComponent(0).isEnabled());
                var target = view.getComponent(0).getDropTarget();
                view.close(); view.close();
                check("view close deactivates and detaches the target without closing Browser",
                        !target.isActive() && target.getComponent() == null
                                && view.getComponent(0).getDropTarget() == null && actual.isAlive());
                return null;
            });
        } catch (Throwable error) { error.printStackTrace(); failures++; }
        finally {
            onEdt(() -> { if (view != null) view.close(); if (window != null) window.dispose(); return null; });
            if (browser != null) browser.close();
        }
        System.out.println("CHECKS=" + checks + " FAILURES=" + failures);
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void foreground() {
        if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.APP_REQUEST_FOREGROUND))
            Desktop.getDesktop().requestForeground(false);
        window.toFront(); window.requestFocus();
    }
    private static boolean hasPageColor() {
        BufferedImage image = new BufferedImage(view.getWidth(), view.getHeight(), BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = image.createGraphics();
        try { view.paint(graphics); return (image.getRGB(image.getWidth() / 2, image.getHeight() / 2) & 0xffffff) == 0x123456; }
        finally { graphics.dispose(); image.flush(); }
    }
    private static boolean await(Callable<Boolean> action) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        do { if (action.call()) return true; Thread.sleep(25); } while (System.nanoTime() < end);
        return false;
    }
    private static <T> T onEdt(Callable<T> action) throws Exception {
        FutureTask<T> task = new FutureTask<>(action); SwingUtilities.invokeLater(task);
        return task.get(5, TimeUnit.SECONDS);
    }
    private static void check(String description, boolean passed) {
        checks++; System.out.println((passed ? "[PASS] " : "[FAIL] ") + description); if (!passed) failures++;
    }
}
