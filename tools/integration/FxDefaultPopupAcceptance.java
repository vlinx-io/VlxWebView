package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.Engine;
import io.vlinx.webview.MouseButton;
import io.vlinx.webview.RenderingMode;
import io.vlinx.webview.browser.callback.OpenPopupCallback;
import io.vlinx.webview.javafx.BrowserView;
import io.vlinx.webview.javafx.callback.DefaultOpenPopupCallback;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.stage.WindowEvent;

/**
 * JavaFX DefaultOpenPopupCallback in an Engine, with the opener in a real window on the secondary display: a page's
 * window.open shows the popup browser in a new window (its view showing the popup browser), the content area has the
 * size window.open asked for (an 800x600 scene when none was asked), the title follows the popup page, the window sits
 * on the opener's display; the popup calling window.close() closes the window, closing the window closes the popup
 * browser.
 */
public final class FxDefaultPopupAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean waitFor(BooleanSupplier condition, long millis) throws InterruptedException {
        long deadline = System.currentTimeMillis() + millis;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) return true;
            Thread.sleep(50);
        }
        return condition.getAsBoolean();
    }

    private static <T> T onFx(java.util.concurrent.Callable<T> action) throws Exception {
        java.util.concurrent.CompletableFuture<T> result = new java.util.concurrent.CompletableFuture<>();
        Platform.runLater(() -> {
            try { result.complete(action.call()); } catch (Exception e) { result.completeExceptionally(e); }
        });
        return result.get(10, TimeUnit.SECONDS);
    }

    private static BrowserView viewIn(Parent parent) {
        for (Node child : parent.getChildrenUnmodifiable()) {
            if (child instanceof BrowserView view) return view;
            if (child instanceof Parent nested) {
                BrowserView found = viewIn(nested);
                if (found != null) return found;
            }
        }
        return null;
    }

    /** The showing stage whose view shows this browser. */
    private static Stage windowOf(Browser browser) throws Exception {
        return onFx(() -> {
            for (Window window : Window.getWindows()) {
                if (window instanceof Stage stage && stage.isShowing() && stage.getScene() != null) {
                    BrowserView view = viewIn(stage.getScene().getRoot());
                    if (view != null && view.getBrowser() == browser) return stage;
                }
            }
            return null;
        });
    }

    private static void click(Browser browser, int x, int y) throws Exception {
        browser.sendMouseMove(x, y, 0).get(5, TimeUnit.SECONDS);
        browser.sendMousePress(x, y, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
        browser.sendMouseRelease(x, y, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String html = path.startsWith("/popup")
                    ? "<!doctype html><title>popup page</title><p>popup"
                    : "<!doctype html><title>opener</title><body style='margin:0'>"
                      + "<button id=sized style='width:200px;height:100px' onclick=\"window.w = window.open('/popup1', 'a', 'width=320,height=240,left=40,top=30')\">sized</button>"
                      + "<button id=plain style='width:200px;height:100px' onclick=\"window.w2 = window.open('/popup2', 'b')\">plain</button>";
            byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        String page = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
        Engine engine = Engine.newInstance(RenderingMode.OFF_SCREEN);
        Stage[] openerFrame = new Stage[1];
        java.util.concurrent.CompletableFuture<Void> started = new java.util.concurrent.CompletableFuture<>();
        Platform.startup(() -> { Platform.setImplicitExit(false); started.complete(null); });
        started.get(10, TimeUnit.SECONDS);
        try {
            Browser opener = engine.newBrowser();
            AtomicReference<OpenPopupCallback.Params> opened = new AtomicReference<>();
            DefaultOpenPopupCallback defaults = new DefaultOpenPopupCallback();
            opener.set(OpenPopupCallback.class, params -> { opened.set(params); return defaults.on(params); });
            onFx(() -> {
                BrowserView view = BrowserView.newInstance(opener);
                openerFrame[0] = new Stage();
                openerFrame[0].setTitle("FxDefaultPopupAcceptance");
                openerFrame[0].setScene(new javafx.scene.Scene(new javafx.scene.layout.StackPane(view), 460, 252));
                Screen target = Screen.getPrimary();
                for (Screen screen : Screen.getScreens()) if (!screen.equals(Screen.getPrimary())) { target = screen; break; }
                javafx.geometry.Rectangle2D bounds = target.getBounds();
                openerFrame[0].setX(bounds.getMinX() + 80);
                openerFrame[0].setY(bounds.getMinY() + 80);
                openerFrame[0].show();
                return null;
            });
            opener.navigation().loadUrlAndWait(page);
            Thread.sleep(500);

            click(opener, 100, 50);
            check("window.open with a size: the default callback is asked", waitFor(() -> opened.get() != null, 10000));
            Browser popup = opened.get().popupBrowser();
            check("the popup is shown in a new window whose view shows the popup browser",
                    waitFor(() -> { try { return windowOf(popup) != null; } catch (Exception e) { return false; } }, 5000));
            Stage window = windowOf(popup);
            double[] content = onFx(() -> new double[] {window.getScene().getWidth(), window.getScene().getHeight(), window.getX(), window.getY()});
            System.out.println("OBSERVED scene " + content[0] + "x" + content[1] + " at " + content[2] + "," + content[3]
                    + " initialBounds " + opened.get().initialBounds());
            check("the scene has the size window.open asked for (320x240)", content[0] == 320 && content[1] == 240);
            check("the title follows the popup page's title", waitFor(() -> {
                try { return "popup page".equals(onFx(window::getTitle)); } catch (Exception e) { return false; }
            }, 5000));
            check("the window is on the opener's display", onFx(() -> {
                var here = Screen.getScreensForRectangle(window.getX(), window.getY(), 1, 1);
                var there = Screen.getScreensForRectangle(openerFrame[0].getX(), openerFrame[0].getY(), 1, 1);
                return !here.isEmpty() && here.equals(there);
            }));
            check("the popup page renders at that size", waitFor(() -> popup.frameBuffer().logicalWidth() == 320, 5000));

            popup.mainFrame().orElseThrow().executeJavaScriptAsync("window.close()");
            check("the popup calls window.close(): its window goes away",
                    waitFor(() -> !popup.isAlive() && onFxSafe(() -> !window.isShowing()), 8000));

            opened.set(null);
            click(opener, 300, 50);
            check("window.open without a size: asked again", waitFor(() -> opened.get() != null, 10000));
            Browser plain = opened.get().popupBrowser();
            check("its window appears", waitFor(() -> { try { return windowOf(plain) != null; } catch (Exception e) { return false; } }, 5000));
            Stage plainWindow = windowOf(plain);
            double[] size = onFx(() -> new double[] {plainWindow.getScene().getWidth(), plainWindow.getScene().getHeight()});
            System.out.println("OBSERVED no-size scene " + size[0] + "x" + size[1] + " initialBounds " + opened.get().initialBounds());
            if (opened.get().initialBounds().size().isEmpty()) {
                check("no size asked: the scene is 800x600 (as 9.5.0)", size[0] == 800 && size[1] == 600);
            } else {
                check("the engine gave a size: the scene has it", size[0] == opened.get().initialBounds().width());
            }
            onFx(() -> { plainWindow.fireEvent(new WindowEvent(plainWindow, WindowEvent.WINDOW_CLOSE_REQUEST)); return null; });
            check("closing the window closes the popup browser", waitFor(() -> !plain.isAlive(), 8000));
        } finally {
            onFx(() -> { if (openerFrame[0] != null) openerFrame[0].close(); return null; });
            engine.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
        System.exit(0);
    }

    private static boolean onFxSafe(java.util.concurrent.Callable<Boolean> action) {
        try {
            return onFx(action);
        } catch (Exception e) {
            return false;
        }
    }
}
