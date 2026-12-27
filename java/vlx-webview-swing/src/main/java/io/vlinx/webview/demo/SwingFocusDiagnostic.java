package io.vlinx.webview.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.swing.BrowserPanel;

import javax.swing.JFrame;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Desktop;
import java.awt.GraphicsEnvironment;
import java.awt.KeyboardFocusManager;
import java.awt.Window;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** Public AWT timing observations; no system input or IME assertions. */
public final class SwingFocusDiagnostic {
    private static final long started = System.nanoTime();
    private static JFrame window;
    private static Component anchor;
    private static Browser browser;
    private static BrowserPanel browserPanel;

    private SwingFocusDiagnostic() { }

    public static void main(String[] args) {
        boolean withBrowser = args.length == 1 && "--browser".equals(args[0]);
        boolean passed = false;
        try {
            if (args.length > 1 || (args.length == 1 && !withBrowser)) {
                throw new IllegalArgumentException("Only --browser or no argument is supported");
            }
            onEdt(() -> {
                anchor = new JPanel();
                anchor.setFocusable(true);
                // Match the successful Compose menu fixture's public JFrame setup.
                window = new JFrame("Swing AWT focus timing diagnostic");
                window.setSize(480, 300);
                window.setContentPane((JPanel) anchor);
                window.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
                window.addWindowFocusListener(new WindowAdapter() {
                    @Override public void windowGainedFocus(WindowEvent event) {
                        snapshot("windowGainedFocus");
                    }
                    @Override public void windowLostFocus(WindowEvent event) {
                        snapshot("windowLostFocus");
                    }
                });
                var environment = GraphicsEnvironment.getLocalGraphicsEnvironment();
                var primary = environment.getDefaultScreenDevice();
                var chosen = primary;
                for (var screen : environment.getScreenDevices()) {
                    if (screen != primary) { chosen = screen; break; }
                }
                var bounds = chosen.getDefaultConfiguration().getBounds();
                window.setLocation(bounds.x + 60, bounds.y + 60);
                window.setVisible(true);
                snapshot("showReturned-beforeBrowser");
                return null;
            });
            observeUntil("afterShow-beforeBrowser", 1500);
            requestFocus("publicFocusRequest-beforeBrowser", false);
            observeUntil("afterFocusRequest-beforeBrowser", 2500);
            requestFocus("foregroundRequest-beforeBrowser", true);
            boolean beforeBrowser = observeUntil("afterForegroundRequest-beforeBrowser", 5000);
            System.out.println("DIAGNOSTIC beforeBrowserFocused=" + beforeBrowser
                    + " browserRequested=" + withBrowser + " browserStarted=false");
            passed = beforeBrowser;
            if (withBrowser && beforeBrowser) {
                Path page = Path.of(System.getProperty("user.home"), "awt-focus-diagnostic.html");
                Files.writeString(page, "<!doctype html><meta charset=utf-8><input id=one>");
                CompletableFuture<Void> loaded = new CompletableFuture<>();
                onEdt(() -> { snapshot("immediatelyBeforeBrowserLaunch"); return null; });
                browser = Browser.launch(BrowserOptions.builder()
                        .hostExecutable(BrowserOptions.defaultHostExecutable())
                        .url(page.toUri().toString()).size(480, 300).deviceScaleFactor(1)
                        .listener(event -> {
                            if (event instanceof BrowserEvent.LoadFinished) loaded.complete(null);
                        }).build());
                loaded.get(20, TimeUnit.SECONDS);
                // Keep the same JPanel while observing host startup; replacement is a later phase.
                boolean afterLaunch = observeUntil("afterBrowserLoad-beforePanelReplacement", 1000);
                System.out.println("DIAGNOSTIC browserStarted=true afterLaunchFocused=" + afterLaunch);
                onEdt(() -> {
                    browserPanel = new BrowserPanel(browser);
                    anchor = browserPanel;
                    window.setContentPane(browserPanel);
                    window.validate();
                    browserPanel.start();
                    snapshot("afterPanelReplacement");
                    return null;
                });
                browserPanel.defaultHandlersReady().get(5, TimeUnit.SECONDS);
                requestFocus("publicFocusRequest-afterBrowser", true);
                passed = observeUntil("afterFocusRequest-afterBrowser", 5000);
            }
        } catch (Throwable error) {
            error.printStackTrace();
            passed = false;
        } finally {
            try {
                onEdt(() -> {
                    if (browserPanel != null) browserPanel.close();
                    if (window != null) window.dispose();
                    return null;
                });
            } catch (Throwable error) { error.printStackTrace(); passed = false; }
            if (browser != null) {
                try { browser.close(); }
                catch (Throwable error) { error.printStackTrace(); passed = false; }
            }
        }
        System.out.println("FOCUS_DIAGNOSTIC_NOT_IME mode=" + (withBrowser ? "browser" : "standalone"));
        System.out.println("CHECKS=1 FAILURES=" + (passed ? 0 : 1));
        System.exit(passed ? 0 : 1);
    }

    private static void requestFocus(String phase, boolean foreground) throws Exception {
        onEdt(() -> {
            if (foreground) {
                boolean supported = Desktop.isDesktopSupported()
                        && Desktop.getDesktop().isSupported(Desktop.Action.APP_REQUEST_FOREGROUND);
                System.out.println("REQUEST phase=" + phase + " foregroundSupported=" + supported);
                if (supported) Desktop.getDesktop().requestForeground(false);
            }
            window.toFront();
            window.requestFocus();
            boolean accepted = anchor.requestFocusInWindow();
            System.out.println("REQUEST phase=" + phase + " componentRequestAccepted=" + accepted);
            snapshot(phase);
            return null;
        });
    }

    private static boolean observeUntil(String phase, long millis) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
        boolean focused;
        do {
            focused = onEdt(() -> window.isActive() && window.isFocused() && anchor.isFocusOwner());
            if (focused) break;
            Thread.sleep(25);
        } while (System.nanoTime() < deadline);
        onEdt(() -> { snapshot(phase); return null; });
        return focused;
    }

    private static void snapshot(String phase) {
        var manager = KeyboardFocusManager.getCurrentKeyboardFocusManager();
        System.out.println("FOCUS phase=" + phase + " at=" + Instant.now()
                + " elapsedMs=" + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
                + " windowShowing=" + window.isShowing() + " windowActive=" + window.isActive()
                + " windowFocused=" + window.isFocused() + " anchorShowing=" + anchor.isShowing()
                + " anchorFocusable=" + anchor.isFocusable() + " anchorEnabled=" + anchor.isEnabled()
                + " panelFocusOwner=" + anchor.isFocusOwner()
                + " windowOwner=" + description(window.getFocusOwner())
                + " managerOwner=" + description(manager.getFocusOwner())
                + " managerActiveIsWindow=" + (manager.getActiveWindow() == window)
                + " managerFocusedIsWindow=" + (manager.getFocusedWindow() == window));
    }

    private static String description(Component value) {
        return value == null ? "null" : value.getClass().getName();
    }

    private static <T> T onEdt(Callable<T> action) throws Exception {
        if (SwingUtilities.isEventDispatchThread()) return action.call();
        FutureTask<T> task = new FutureTask<>(action);
        SwingUtilities.invokeLater(task);
        return task.get(5, TimeUnit.SECONDS);
    }
}
