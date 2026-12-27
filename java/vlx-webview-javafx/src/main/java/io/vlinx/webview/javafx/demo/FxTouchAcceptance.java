package io.vlinx.webview.javafx.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.javafx.BrowserView;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.event.Event;
import javafx.event.EventType;
import javafx.geometry.Point2D;
import javafx.geometry.Rectangle2D;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.input.PickResult;
import javafx.scene.input.TouchEvent;
import javafx.scene.input.TouchPoint;
import javafx.scene.layout.StackPane;
import javafx.stage.Screen;
import javafx.stage.Stage;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Internal integration acceptance suite forwarding synthetic JavaFX touch events to the web page.
 * Evaluates DOM touch events received by the page; does not inject OS-level input or test physical touch hardware.
 */
public final class FxTouchAcceptance extends Application {
    private static final int WIDTH = 900;
    private static final int HEIGHT = 640;
    private static final String PAGE = """
            <!doctype html><meta charset="utf-8"><title>Touch Internal Acceptance</title>
            <style>html,body{margin:0;width:100%;height:100%;touch-action:none;background:#eef4f8}</style>
            <p>Synthetic touch internal acceptance</p>
            <script>
            window.__touchEvents=[];
            for(const type of ['touchstart','touchmove','touchend','touchcancel']){
              document.addEventListener(type,event=>{
                const points=list=>Array.from(list,p=>({id:p.identifier,x:p.clientX,y:p.clientY}));
                window.__touchEvents.push({type,touches:points(event.touches),changed:points(event.changedTouches)});
                event.preventDefault();
              },{passive:false});
            }
            window.__lastTouch=type=>window.__touchEvents.filter(e=>e.type===type).at(-1);
            window.__near=(point,x,y)=>!!point&&Math.abs(point.x-x)<2&&Math.abs(point.y-y)<2;
            </script>
            """;
    private final List<String> failures = new ArrayList<>();
    private final List<String> diagnostics = new ArrayList<>();
    private final long diagnosticStart = System.nanoTime();
    private Path diagnosticOutput;
    private Browser browser;
    private BrowserView view;
    private Button focusTarget;
    private Stage stage;
    private int checks;
    private int eventSet;

    public static void main(String[] args) {
        launch(args);
    }

    @Override
    public void start(Stage primaryStage) {
        Platform.setImplicitExit(false);
        stage = primaryStage;
        Screen screen = Screen.getScreens().stream()
                .filter(candidate -> candidate != Screen.getPrimary())
                .findFirst().orElse(Screen.getPrimary());
        Rectangle2D bounds = screen.getVisualBounds();
        double scale = screen.getDpi() > 150 ? 2.0 : 1.0;
        Thread worker = new Thread(() -> run(bounds, scale), "fx-touch-acceptance");
        worker.setDaemon(false);
        worker.start();
    }

    private void run(Rectangle2D bounds, double scale) {
        int exit;
        try {
            Path output = Path.of(System.getProperty("vlxwebview.touch.output",
                    "target/fx-touch-acceptance"));
            Files.createDirectories(output);
            diagnosticOutput = output.resolve("touch-focus-diagnostics.json");
            Path page = output.resolve("touch-page.html").toAbsolutePath();
            Files.writeString(page, PAGE);
            Path host = BrowserOptions.defaultHostExecutable();
            if (host == null) throw new IllegalStateException("Host executable not found; specify via -Dvlxwebview.host=<path>");
            CompletableFuture<Void> loaded = new CompletableFuture<>();
            browser = Browser.launch(BrowserOptions.builder().hostExecutable(host)
                    .url(page.toUri().toString()).size(WIDTH, HEIGHT).deviceScaleFactor(scale)
                    .listener(event -> {
                        if (event instanceof BrowserEvent.LoadFinished) loaded.complete(null);
                    }).build());
            onFx(() -> {
                view = new BrowserView(browser);
                focusTarget = new Button("Native Focus Target");
                StackPane.setAlignment(focusTarget, javafx.geometry.Pos.BOTTOM_RIGHT);
                stage.setScene(new Scene(new StackPane(view, focusTarget), WIDTH, HEIGHT));
                stage.setTitle("VlxWebView JavaFX Touch Acceptance");
                stage.setX(bounds.getMinX() + (bounds.getWidth() - WIDTH) / 2);
                stage.setY(bounds.getMinY() + (bounds.getHeight() - HEIGHT) / 2);
                stage.show();
                view.start();
                stage.requestFocus();
                view.requestFocus();
                return null;
            });
            loaded.get(30, TimeUnit.SECONDS);
            await("Page and view are ready", "Array.isArray(window.__touchEvents)&&innerWidth>0&&innerHeight>0");
            awaitInitialFocus();
            runChecks();
        } catch (Throwable error) {
            error.printStackTrace();
            failures.add("Acceptance run threw exception: " + error.getClass().getSimpleName());
        } finally {
            try {
                if (view != null) recordDiagnostic("before-cleanup");
            } catch (Exception error) {
                error.printStackTrace();
                failures.add("Failed to read touch focus diagnostics");
            }
            try {
                if (diagnosticOutput != null) {
                    Files.writeString(diagnosticOutput, "[\n" + String.join(",\n", diagnostics) + "\n]\n");
                }
            } catch (Exception error) {
                error.printStackTrace();
                failures.add("Failed to write touch focus diagnostics");
            }
            try {
                onFx(() -> {
                    if (view != null) view.close();
                    stage.close();
                    return null;
                });
            } catch (Exception error) {
                error.printStackTrace();
                failures.add("Failed to close JavaFX BrowserView");
            }
            if (browser != null) {
                try { browser.close(); }
                catch (Exception error) {
                    error.printStackTrace();
                    failures.add("Failed to close Browser");
                }
            }
        }
        System.out.println("CHECKS=" + checks + " FAILURES=" + failures.size());
        failures.forEach(message -> System.out.println("FAIL " + message));
        exit = failures.isEmpty() ? 0 : 1;
        Platform.exit();
        System.exit(exit);
    }

    private void runChecks() throws Exception {
        fire(TouchEvent.TOUCH_PRESSED, 1, TouchPoint.State.PRESSED, 80, 90);
        await("Single touch press uses view coordinates", "(()=>{const e=__lastTouch('touchstart');return e&&e.touches.length===1&&__near(e.changed[0],80,90)})()");
        eval("window.__firstTouchId=__lastTouch('touchstart').changed[0].id");
        fire(TouchEvent.TOUCH_MOVED, 1, TouchPoint.State.MOVED, 100, 110);
        await("Touch move preserves identifier and view coordinates", "(()=>{const e=__lastTouch('touchmove');return e&&e.changed[0].id===__firstTouchId&&__near(e.changed[0],100,110)})()");
        fire(TouchEvent.TOUCH_PRESSED, 2, TouchPoint.State.PRESSED, 180, 190);
        await("Second touch point joins with distinct identifier", "(()=>{const e=__lastTouch('touchstart');return e&&e.touches.length===2&&e.touches[0].id!==e.touches[1].id&&e.touches.some(p=>p.id===__firstTouchId)})()");
        fire(TouchEvent.TOUCH_RELEASED, 1, TouchPoint.State.RELEASED, 100, 110);
        await("Releasing first touch point retains second touch point", "(()=>{const e=__lastTouch('touchend');return e&&e.changed[0].id===__firstTouchId&&e.touches.length===1&&__near(e.touches[0],180,190)})()");
        onFx(() -> { focusTarget.requestFocus(); return null; });
        recordDiagnostic("after-focus-target-requested");
        await("Focus loss cancels active touches at view coordinates", "(()=>{const e=__lastTouch('touchcancel');return e&&e.touches.length===0&&__near(e.changed[0],180,190)})()");
        eval("window.__cancelCount=__touchEvents.filter(e=>e.type==='touchcancel').length");
        onFx(() -> { view.requestFocus(); focusTarget.requestFocus(); return null; });
        recordDiagnostic("after-repeated-focus-switch");
        Thread.sleep(250);
        check("Repeated focus loss does not emit duplicate touchcancel", isTrue("__touchEvents.filter(e=>e.type==='touchcancel').length===__cancelCount"));
        recordDiagnostic("after-duplicate-blur-check");
        onFx(() -> { view.requestFocus(); return null; });
        recordDiagnostic("after-view-focus-restored");
        fire(TouchEvent.TOUCH_PRESSED, 3, TouchPoint.State.PRESSED, 220, 230);
        await("New touch sequence starts after focus restoration", "(()=>{const e=__lastTouch('touchstart');return e&&e.touches.length===1&&__near(e.changed[0],220,230)})()");
        onFx(() -> { view.close(); return null; });
        recordDiagnostic("after-view-closed");
        await("Closing view cancels active touch without shifting coordinates", "(()=>{const e=__lastTouch('touchcancel');return e&&e.touches.length===0&&__near(e.changed[0],220,230)})()");
        eval("window.__closedEventCount=__touchEvents.length");
        fire(TouchEvent.TOUCH_PRESSED, 4, TouchPoint.State.PRESSED, 260, 270);
        Thread.sleep(250);
        check("Closed view does not forward late touch events", isTrue("__touchEvents.length===__closedEventCount"));
        recordDiagnostic("after-late-touch-check");
    }

    private void fire(EventType<TouchEvent> type, int id, TouchPoint.State state, double x, double y)
            throws Exception {
        recordDiagnostic("before-firing-" + type.getName());
        onFx(() -> {
            Point2D screen = view.localToScreen(x, y);
            if (screen == null) throw new IllegalStateException("BrowserView is not attached to a native window");
            TouchPoint point = new TouchPoint(id, state, x, y, screen.getX(), screen.getY(),
                    view, new PickResult(view, x, y));
            Event.fireEvent(view, new TouchEvent(type, point, List.of(point), ++eventSet,
                    false, false, false, false));
            return null;
        });
        recordDiagnostic("after-firing-" + type.getName());
    }

    private Object eval(String script) throws Exception {
        return browser.executeJavaScript(script).get(5, TimeUnit.SECONDS);
    }

    private boolean isTrue(String expression) throws Exception {
        return Boolean.TRUE.equals(eval(expression));
    }

    private void await(String label, String expression) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        boolean passed;
        do {
            passed = isTrue(expression);
            if (passed) break;
            Thread.sleep(50);
        } while (System.nanoTime() < deadline);
        check(label, passed);
        recordDiagnostic("after-check: " + label);
    }

    /** Waits for public focus properties to settle; this precondition does not count toward the 10 page assertions. */
    private void awaitInitialFocus() throws Exception {
        recordDiagnostic("initial-focus-precondition-start");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        do {
            if (onFx(() -> stage.isShowing() && stage.isFocused()
                    && stage.getScene().getFocusOwner() == view && view.isFocused())) {
                recordDiagnostic("initial-focus-precondition-met");
                return;
            }
            Thread.sleep(50);
        } while (System.nanoTime() < deadline);
        recordDiagnostic("initial-focus-precondition-timeout");
        throw new IllegalStateException("Test stage and BrowserView did not acquire input focus within 5 seconds");
    }

    /** Records public focus properties of this test stage and fixed test page touch events only. */
    private void recordDiagnostic(String phase) throws Exception {
        String focus = onFx(() -> {
            Node owner = stage.getScene() == null ? null : stage.getScene().getFocusOwner();
            String category = owner == null ? "none" : owner == view ? "view"
                    : owner == focusTarget ? "target" : "other";
            return "\"stageShowing\":" + stage.isShowing()
                    + ",\"stageFocused\":" + stage.isFocused()
                    + ",\"sceneFocusOwner\":" + jsonString(category)
                    + ",\"viewFocused\":" + (view != null && view.isFocused())
                    + ",\"targetFocused\":" + (focusTarget != null && focusTarget.isFocused());
        });
        String row = "{\"phase\":" + jsonString(phase) + ",\"elapsedNanos\":"
                + (System.nanoTime() - diagnosticStart) + "," + focus;
        try {
            Object value = eval("JSON.stringify(window.__touchEvents??[])");
            if (!(value instanceof String events)) {
                throw new IllegalStateException("Test page touch event log did not return a JSON string");
            }
            diagnostics.add(row + ",\"touchEvents\":" + events + "}");
        } catch (Exception error) {
            diagnostics.add(row + ",\"domReadError\":"
                    + jsonString(error.getClass().getSimpleName()) + "}");
            throw error;
        }
    }

    private static String jsonString(String value) {
        StringBuilder result = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '"' || c == '\\') result.append('\\').append(c);
            else if (c < 0x20) result.append(String.format("\\u%04x", (int) c));
            else result.append(c);
        }
        return result.append('"').toString();
    }

    private void check(String label, boolean passed) {
        checks++;
        System.out.println((passed ? "PASS " : "FAIL ") + label);
        if (!passed) failures.add(label);
    }

    private static <T> T onFx(Callable<T> action) throws Exception {
        CompletableFuture<T> result = new CompletableFuture<>();
        Platform.runLater(() -> {
            try { result.complete(action.call()); }
            catch (Throwable error) { result.completeExceptionally(error); }
        });
        return result.get(5, TimeUnit.SECONDS);
    }
}
