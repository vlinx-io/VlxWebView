package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.javafx.BrowserView;
import io.vlinx.webview.javafx.graphics.BitmapImage;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javafx.application.Platform;
import javafx.geometry.Rectangle2D;
import javafx.scene.Scene;
import javafx.scene.image.Image;
import javafx.scene.paint.Color;
import javafx.stage.Screen;
import javafx.stage.Stage;

/** JavaFX BrowserView factory/getBrowser and BitmapImage, in a real stage on the secondary display. */
public final class FxBrowserViewAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static <T> T fx(java.util.concurrent.Callable<T> task) throws Exception {
        CompletableFuture<T> result = new CompletableFuture<>();
        Platform.runLater(() -> {
            try { result.complete(task.call()); } catch (Throwable e) { result.completeExceptionally(e); }
        });
        return result.get(10, TimeUnit.SECONDS);
    }

    public static void main(String[] args) throws Exception {
        CompletableFuture<Void> started = new CompletableFuture<>();
        Platform.startup(() -> { Platform.setImplicitExit(false); started.complete(null); });
        started.get(10, TimeUnit.SECONDS);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] bytes = "<!doctype html><body style='margin:0;background:#f00;height:100vh'>".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).build());
        Stage stage = fx(() -> {
            BrowserView view = BrowserView.newInstance(browser);
            Stage s = new Stage();
            s.setTitle("FxBrowserViewAcceptance");
            s.setScene(new Scene(view, 440, 380));
            Screen target = Screen.getPrimary();
            for (Screen screen : Screen.getScreens()) if (!screen.equals(Screen.getPrimary())) { target = screen; break; }
            Rectangle2D bounds = target.getVisualBounds();
            s.setX(bounds.getMinX() + (bounds.getWidth() - 440) / 2);
            s.setY(bounds.getMinY() + (bounds.getHeight() - 380) / 2);
            s.show();
            return s;
        });
        try {
            BrowserView view = (BrowserView) stage.getScene().getRoot();
            check("newInstance / getBrowser", view.getBrowser() == browser);
            browser.navigation().loadUrlAndWait("http://127.0.0.1:" + server.getAddress().getPort() + "/");
            Thread.sleep(600);
            var bitmap = browser.bitmap();
            Image image = BitmapImage.toToolkit(bitmap);
            Color center = image.getPixelReader().getColor(bitmap.width() / 2, bitmap.height() / 2);
            System.out.println("OBSERVED BitmapImage " + (int) image.getWidth() + "x" + (int) image.getHeight() + " center=" + center);
            check("BitmapImage.toToolkit: a JavaFX image of the rendered page", (int) image.getWidth() == bitmap.width()
                    && (int) image.getHeight() == bitmap.height() && center.getRed() > 0.99 && center.getGreen() < 0.01 && center.getBlue() < 0.01);
        } finally {
            fx(() -> { stage.close(); return null; });
            browser.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
        System.exit(0);
    }
}
