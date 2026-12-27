package io.vlinx.webview.javafx.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.javafx.BrowserView;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.image.ImageView;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;

/** Public StackPane client with real Browser frames and toolkit focus/lifetime. */
public final class PublicViewAcceptance {
    private static int checks, failures;
    private static Stage stage;
    private static BrowserView view;

    public static void main(String[] args) throws Exception {
        Platform.startup(() -> Platform.setImplicitExit(false));
        Browser browser = null;
        try {
            onFx(() -> {
                stage = new Stage(); stage.setTitle("JavaFX public BrowserView");
                stage.setScene(new Scene(new StackPane(), 360, 220)); stage.show();
                return null;
            });
            Path page = Path.of(System.getProperty("user.home"), "public-view.html");
            Files.writeString(page, "<!doctype html><style>body{margin:0;background:#123456}</style>");
            CompletableFuture<Void> loaded = new CompletableFuture<>();
            browser = Browser.launch(BrowserOptions.builder().hostExecutable(BrowserOptions.defaultHostExecutable())
                    .url(page.toUri().toString()).size(360, 220).deviceScaleFactor(1)
                    .listener(event -> { if (event instanceof BrowserEvent.LoadFinished) loaded.complete(null); }).build());
            loaded.get(20, TimeUnit.SECONDS);
            Browser actual = browser;
            onFx(() -> {
                view = BrowserView.newInstance(actual);
                StackPane parent = view;
                stage.getScene().setRoot(parent); parent.applyCss(); parent.layout();
                stage.toFront(); stage.requestFocus(); view.requestFocus();
                check("factory retains the actual Browser", view.getBrowser() == actual);
                check("StackPane lays out the main image to the viewport", mainImage().getFitWidth() == view.getWidth()
                        && mainImage().getFitHeight() == view.getHeight());
                check("main and popup render layers keep independent layout",
                        !view.getChildren().get(0).isManaged() && !view.getChildren().get(1).isManaged());
                return null;
            });
            check("factory displays actual Browser frame color", await(() -> onFx(() ->
                    (view.snapshot(null, null).getPixelReader().getArgb(5, 5) & 0xffffff) == 0x123456)));
            check("public requestFocus obtains actual JavaFX focus", await(() -> onFx(() -> stage.isFocused() && view.isFocused())));
            onFx(() -> {
                var drag = view.dragAndDrop();
                check("DnD defaults enable both controls", drag.isEnabled() && drag.isExternalDragEnabled());
                drag.disableExternalDrag();
                check("external disable preserves total DnD", drag.isEnabled() && !drag.isExternalDragEnabled());
                drag.disable(); drag.enableExternalDrag();
                check("external enable preserves disabled total DnD", !drag.isEnabled() && drag.isExternalDragEnabled());
                drag.enable();
                check("both controls can be restored", drag.isEnabled() && drag.isExternalDragEnabled());
                view.setDisable(true);
                check("public Node disable applies to the view", view.isDisabled());
                view.setDisable(false); view.setVisible(false);
                check("public Node hide applies to the view", !view.isVisible());
                view.setVisible(true);
                stage.setWidth(stage.getWidth() + 40);
                return null;
            });
            check("resized StackPane keeps the image fitted", await(() -> onFx(() ->
                    mainImage().getFitWidth() == view.getWidth() && view.getWidth() > 360)));
            onFx(() -> {
                view.close(); view.close();
                check("view close releases render image references and leaves Browser alive",
                        mainImage().getImage() == null && ((ImageView) view.getChildren().get(1)).getImage() == null && actual.isAlive());
                return null;
            });
        } catch (Throwable error) { error.printStackTrace(); failures++; }
        finally {
            onFx(() -> { if (view != null) view.close(); if (stage != null) stage.close(); return null; });
            if (browser != null) browser.close();
            Platform.exit();
        }
        System.out.println("CHECKS=" + checks + " FAILURES=" + failures);
        System.exit(failures == 0 ? 0 : 1);
    }

    private static ImageView mainImage() { return (ImageView) view.getChildren().get(0); }
    private static boolean await(Callable<Boolean> action) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        do { if (action.call()) return true; Thread.sleep(25); } while (System.nanoTime() < end);
        return false;
    }
    private static <T> T onFx(Callable<T> action) throws Exception {
        FutureTask<T> task = new FutureTask<>(action); Platform.runLater(task); return task.get(5, TimeUnit.SECONDS);
    }
    private static void check(String description, boolean passed) {
        checks++; System.out.println((passed ? "[PASS] " : "[FAIL] ") + description); if (!passed) failures++;
    }
}
