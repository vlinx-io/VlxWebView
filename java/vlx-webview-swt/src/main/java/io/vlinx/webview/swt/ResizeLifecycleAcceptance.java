package io.vlinx.webview.swt;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;

/** Real SWT widget resize lifecycle test with controlled resize responses; does not test physical DPI or host negotiation. */
public final class ResizeLifecycleAcceptance {
    private record Request(int width, int height, CompletableFuture<Void> reply) {}
    private static final List<Request> requests = new ArrayList<>();
    private static Display display;
    private static BrowserCanvas canvas;
    private static int checks;
    private static int failures;

    private static void check(String name, boolean accepted) {
        checks++;
        if (!accepted) failures++;
        System.out.println((accepted ? "PASS " : "FAIL ") + name);
        if (!accepted) throw new AssertionError(name);
    }

    private static void pump(long millis) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
        while (System.nanoTime() < deadline) {
            if (!display.readAndDispatch()) Thread.sleep(10);
        }
    }

    private static void await(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() >= deadline) throw new AssertionError("Timed out waiting for resize request");
            if (!display.readAndDispatch()) Thread.sleep(10);
        }
    }

    private static Request resize(int width, int height) throws Exception {
        int count = requests.size();
        canvas.setSize(width, height);
        await(() -> requests.size() > count);
        return requests.get(requests.size() - 1);
    }

    private static boolean unchangedAfter(int count, long failureCount) throws Exception {
        pump(300);
        return requests.size() == count && canvas.negotiationFailures() == failureCount;
    }

    private static void runChecks(Browser browser) throws Exception {
        Request oldA = resize(610, 390);
        check("Widget resize dispatches async request", oldA.width() == 610 && oldA.height() == 390);
        Request oldB = resize(620, 400);
        Request currentA = resize(610, 390);
        check("Returning to same size issues a distinct request", currentA != oldA && currentA.width() == oldA.width());
        int count = requests.size();
        long failureCount = canvas.negotiationFailures();
        oldA.reply().completeExceptionally(new IllegalStateException("Stale response A"));
        check("Stale same-size failure does not clobber current request", unchangedAfter(count, failureCount));
        oldB.reply().completeExceptionally(new IllegalStateException("Stale response B"));
        check("Stale different-size failure does not clobber current request", unchangedAfter(count, failureCount));
        int beforeRetry = count;
        currentA.reply().completeExceptionally(new IllegalStateException("Current request failed"));
        await(() -> requests.size() == beforeRetry + 1);
        Request retry = requests.get(requests.size() - 1);
        check("Current request failure triggers a single retry", canvas.negotiationFailures() == failureCount + 1
                && retry.width() == currentA.width() && retry.height() == currentA.height());
        retry.reply().complete(null);

        Request closing = resize(630, 410);
        count = requests.size();
        failureCount = canvas.negotiationFailures();
        canvas.dispose();
        closing.reply().completeExceptionally(new IllegalStateException("Late failure after dispose"));
        check("No retry after disposal and caller Browser remains alive", unchangedAfter(count, failureCount) && browser.isAlive());
    }

    public static void main(String[] args) {
        Browser browser = null;
        Shell window = null;
        try {
            browser = Browser.launch(BrowserOptions.builder().url("about:blank").size(500, 350).build());
            display = new Display();
            window = new Shell(display);
            window.setText("VlxWebView SWT Resize Lifecycle");
            canvas = new BrowserCanvas(window, browser, (width, height, scale) -> {
                CompletableFuture<Void> reply = new CompletableFuture<>();
                requests.add(new Request(width, height, reply));
                return reply;
            });
            canvas.setBounds(0, 0, 500, 350);
            var monitors = display.getMonitors();
            var monitor = monitors.length > 1 ? monitors[1] : display.getPrimaryMonitor();
            var bounds = monitor.getClientArea();
            window.setBounds(bounds.x + 60, bounds.y + 60, 720, 500);
            window.open();
            canvas.start();
            pump(300);
            runChecks(browser);
        } catch (Throwable error) {
            failures++;
            error.printStackTrace(System.err);
        } finally {
            if (canvas != null && !canvas.isDisposed()) canvas.dispose();
            if (window != null && !window.isDisposed()) window.dispose();
            requests.forEach(request -> request.reply().complete(null));
            if (display != null && !display.isDisposed()) display.dispose();
            if (browser != null) browser.close();
        }
        System.out.printf("CHECKS=%d FAILURES=%d%n", checks, failures);
        System.exit(failures == 0 && checks == 6 ? 0 : 1);
    }
}
