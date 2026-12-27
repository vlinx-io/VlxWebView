package io.vlinx.webview.javafx;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.layout.Pane;
import javafx.stage.Screen;
import javafx.stage.Stage;

/** Verifies real Scene lifecycle and controlled resize request handling without testing physical DPI or native host resize negotiation. */
public final class ResizeLifecycleAcceptance {
    private record Request(int width, int height, CompletableFuture<Void> reply) {}
    private static final List<Request> requests = new ArrayList<>();
    private static BrowserView view;
    private static Stage window;
    private static Pane root;
    private static int checks;
    private static int failures;

    private static <T> T ui(Supplier<T> action) throws Exception {
        CompletableFuture<T> result = new CompletableFuture<>();
        Platform.runLater(() -> {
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
        ui(() -> { view.resize(width, height); return null; });
        await(() -> requests.size() > count);
        return ui(() -> requests.get(requests.size() - 1));
    }

    private static boolean unchangedAfter(int count, long failureCount) throws Exception {
        Thread.sleep(300);
        return ui(() -> requests.size() == count && view.negotiationFailures() == failureCount);
    }

    private static void runChecks(Browser browser) throws Exception {
        Request oldA = resize(610, 390);
        check("Component size change triggers async resize request", oldA.width() == 610 && oldA.height() == 390);
        Request oldB = resize(620, 400);
        Request currentA = resize(610, 390);
        check("Returning to previous dimensions produces a distinct request", currentA != oldA && currentA.width() == oldA.width());
        int count = ui(requests::size);
        long failureCount = ui(view::negotiationFailures);
        oldA.reply().completeExceptionally(new IllegalStateException("Stale A response"));
        check("Stale same-size failure does not override current request", unchangedAfter(count, failureCount));
        oldB.reply().completeExceptionally(new IllegalStateException("Stale B response"));
        check("Stale different-size failure does not override current request", unchangedAfter(count, failureCount));
        int beforeRetry = count;
        currentA.reply().completeExceptionally(new IllegalStateException("Current request failed"));
        await(() -> requests.size() == beforeRetry + 1);
        Request retry = ui(() -> requests.get(requests.size() - 1));
        check("Current request failure schedules a retry", ui(view::negotiationFailures) == failureCount + 1
                && retry.width() == currentA.width() && retry.height() == currentA.height());
        retry.reply().complete(null);

        Request detached = resize(630, 410);
        count = ui(requests::size);
        failureCount = ui(view::negotiationFailures);
        ui(() -> { root.getChildren().remove(view); return null; });
        detached.reply().completeExceptionally(new IllegalStateException("Late after detach"));
        check("Late failure after scene removal does not restart timer", unchangedAfter(count, failureCount));
        int beforeAttach = count;
        ui(() -> { root.getChildren().add(view); return null; });
        await(() -> requests.size() > beforeAttach);
        Request attached = ui(() -> requests.get(requests.size() - 1));
        check("Re-attaching to scene renegotiates the same dimensions", attached.width() == detached.width()
                && attached.height() == detached.height());
        attached.reply().complete(null);

        Request closing = resize(640, 420);
        count = ui(requests::size);
        failureCount = ui(view::negotiationFailures);
        ui(() -> { view.close(); return null; });
        closing.reply().completeExceptionally(new IllegalStateException("Late after close"));
        check("No retry after close while caller Browser remains alive", unchangedAfter(count, failureCount) && browser.isAlive());
    }

    public static void main(String[] args) {
        Browser browser = null;
        boolean platformStarted = false;
        try {
            CompletableFuture<Void> started = new CompletableFuture<>();
            Platform.startup(() -> { Platform.setImplicitExit(false); started.complete(null); });
            started.get(5, TimeUnit.SECONDS);
            platformStarted = true;
            browser = Browser.launch(BrowserOptions.builder().url("about:blank").size(500, 350).build());
            Browser current = browser;
            ui(() -> {
                view = new BrowserView(current, false, (width, height, scale) -> {
                    CompletableFuture<Void> reply = new CompletableFuture<>();
                    requests.add(new Request(width, height, reply));
                    return reply;
                });
                view.setManaged(false);
                view.resize(500, 350);
                root = new Pane(view);
                window = new Stage();
                window.setTitle("VlxWebView JavaFX Resize Lifecycle");
                window.setScene(new Scene(root, 700, 480));
                var screens = Screen.getScreens();
                var screen = screens.size() > 1 ? screens.get(1) : Screen.getPrimary();
                window.setX(screen.getVisualBounds().getMinX() + 60);
                window.setY(screen.getVisualBounds().getMinY() + 60);
                window.show();
                view.start();
                return null;
            });
            Thread.sleep(300);
            runChecks(browser);
        } catch (Throwable error) {
            failures++;
            error.printStackTrace(System.err);
        } finally {
            if (platformStarted) {
                try {
                    ui(() -> {
                        if (view != null) view.close();
                        if (window != null) window.hide();
                        requests.forEach(request -> request.reply().complete(null));
                        return null;
                    });
                } catch (Throwable error) { failures++; error.printStackTrace(System.err); }
                Platform.exit();
            }
            if (browser != null) browser.close();
        }
        System.out.printf("CHECKS=%d FAILURES=%d%n", checks, failures);
        System.exit(failures == 0 && checks == 8 ? 0 : 1);
    }
}
