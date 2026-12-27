package io.vlinx.webview.swing;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import java.awt.Insets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import javax.swing.JFrame;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;

/** Real component lifecycle and controlled resize responses; does not verify physical DPI or host size negotiation. */
public final class ResizeLifecycleAcceptance {
    private record Request(int width, int height, CompletableFuture<Void> reply) {}
    private static final List<Request> requests = new ArrayList<>();
    private static BrowserPanel panel;
    private static JFrame window;
    private static int checks;
    private static int failures;

    private static <T> T ui(Supplier<T> action) throws Exception {
        CompletableFuture<T> result = new CompletableFuture<>();
        SwingUtilities.invokeLater(() -> {
            try { result.complete(action.get()); }
            catch (Throwable error) { result.completeExceptionally(error); }
        });
        return result.get(5, TimeUnit.SECONDS);
    }

    private static void check(String name, boolean accepted) {
        checks++;
        if (!accepted) failures++;
        System.out.println((accepted ? "PASS " : "FAIL ") + name);
        if (!accepted) throw new AssertionError(name);
    }

    private static void await(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!ui(condition::getAsBoolean)) {
            if (System.nanoTime() >= deadline) throw new AssertionError("Timed out waiting for resize request");
            Thread.sleep(20);
        }
    }

    private static Request resize(int width, int height) throws Exception {
        int count = ui(requests::size);
        ui(() -> {
            Insets insets = window.getInsets();
            window.setSize(width + insets.left + insets.right, height + insets.top + insets.bottom);
            window.validate();
            return null;
        });
        await(() -> requests.size() > count);
        return ui(() -> requests.get(requests.size() - 1));
    }

    private static boolean unchangedAfter(int count, long failureCount) throws Exception {
        Thread.sleep(300);
        return ui(() -> requests.size() == count && panel.negotiationFailures() == failureCount);
    }

    private static void runChecks(Browser browser) throws Exception {
        Request oldA = resize(610, 390);
        check("Component size change sends an async request", oldA.width() == 610 && oldA.height() == 390);
        Request oldB = resize(620, 400);
        Request currentA = resize(610, 390);
        check("Returning to the same size still creates an independent request", currentA != oldA && currentA.width() == oldA.width());
        int count = ui(requests::size);
        long failureCount = ui(panel::negotiationFailures);
        oldA.reply().completeExceptionally(new IllegalStateException("Stale A response"));
        check("Stale same-size failure does not overwrite current request", unchangedAfter(count, failureCount));
        oldB.reply().completeExceptionally(new IllegalStateException("Stale B response"));
        check("Stale different-size failure does not overwrite current request", unchangedAfter(count, failureCount));
        int beforeRetry = count;
        currentA.reply().completeExceptionally(new IllegalStateException("Current request failed"));
        await(() -> requests.size() == beforeRetry + 1);
        Request retry = ui(() -> requests.get(requests.size() - 1));
        check("Current failure retains a retry", ui(panel::negotiationFailures) == failureCount + 1
                && retry.width() == currentA.width() && retry.height() == currentA.height());
        retry.reply().complete(null);

        Request detached = resize(630, 410);
        count = ui(requests::size);
        failureCount = ui(panel::negotiationFailures);
        ui(() -> { window.setContentPane(new JPanel()); window.validate(); return null; });
        detached.reply().completeExceptionally(new IllegalStateException("Late response after removal"));
        check("Late failure after removal does not restart timer", unchangedAfter(count, failureCount));
        int beforeAttach = count;
        ui(() -> { window.setContentPane(panel); window.validate(); return null; });
        await(() -> requests.size() > beforeAttach);
        Request attached = ui(() -> requests.get(requests.size() - 1));
        check("Reattaching renegotiates the same size", attached.width() == detached.width()
                && attached.height() == detached.height());
        attached.reply().complete(null);

        Request closing = resize(640, 420);
        count = ui(requests::size);
        failureCount = ui(panel::negotiationFailures);
        ui(() -> { panel.close(); return null; });
        closing.reply().completeExceptionally(new IllegalStateException("Late response after close"));
        check("No retry after close and caller Browser remains alive", unchangedAfter(count, failureCount) && browser.isAlive());
    }

    public static void main(String[] args) {
        Browser browser = null;
        try {
            browser = Browser.launch(BrowserOptions.builder().url("about:blank").size(500, 350).build());
            Browser current = browser;
            ui(() -> {
                panel = new BrowserPanel(current, (width, height, scale) -> {
                    CompletableFuture<Void> reply = new CompletableFuture<>();
                    requests.add(new Request(width, height, reply));
                    return reply;
                });
                window = new JFrame("VlxWebView Swing Resize Lifecycle");
                window.setContentPane(panel);
                window.pack();
                var environment = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment();
                var main = environment.getDefaultScreenDevice();
                var target = main;
                for (var device : environment.getScreenDevices()) {
                    if (device != main) { target = device; break; }
                }
                var bounds = target.getDefaultConfiguration().getBounds();
                window.setLocation(bounds.x + Math.max(0, (bounds.width - window.getWidth()) / 2),
                        bounds.y + Math.max(0, (bounds.height - window.getHeight()) / 2));
                window.setVisible(true);
                panel.start();
                return null;
            });
            Thread.sleep(300);
            runChecks(browser);
        } catch (Throwable error) {
            failures++;
            error.printStackTrace(System.err);
        } finally {
            try {
                ui(() -> {
                    if (panel != null) panel.close();
                    if (window != null) window.dispose();
                    requests.forEach(request -> request.reply().complete(null));
                    return null;
                });
            } catch (Throwable error) { failures++; error.printStackTrace(System.err); }
            if (browser != null) browser.close();
        }
        System.out.printf("CHECKS=%d FAILURES=%d%n", checks, failures);
        System.exit(failures == 0 && checks == 8 ? 0 : 1);
    }
}
