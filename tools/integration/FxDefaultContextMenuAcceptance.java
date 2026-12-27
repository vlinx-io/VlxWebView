package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.MouseButton;
import io.vlinx.webview.browser.callback.ShowContextMenuCallback;
import io.vlinx.webview.javafx.BrowserView;
import io.vlinx.webview.javafx.callback.DefaultShowContextMenuCallback;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javafx.application.Platform;
import javafx.geometry.Point2D;
import javafx.geometry.Rectangle2D;
import javafx.scene.Scene;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.MenuItem;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.Window;

/** The JavaFX DefaultShowContextMenuCallback on real right clicks in a window on the secondary display. No clipboard command is clicked. */
public final class FxDefaultContextMenuAcceptance {
    private static int checks;
    private static Browser browser;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean waitFor(java.util.function.BooleanSupplier condition, int millis) throws InterruptedException {
        for (int i = 0; i < millis / 50; i++) {
            if (condition.getAsBoolean()) return true;
            Thread.sleep(50);
        }
        return condition.getAsBoolean();
    }

    private static String js(String script) {
        Object value = browser.mainFrame().orElseThrow().executeJavaScript(script);
        return String.valueOf(value);
    }

    private static <T> T fx(java.util.concurrent.Callable<T> task) throws Exception {
        CompletableFuture<T> result = new CompletableFuture<>();
        Platform.runLater(() -> {
            try { result.complete(task.call()); } catch (Throwable e) { result.completeExceptionally(e); }
        });
        return result.get(10, TimeUnit.SECONDS);
    }

    private static ContextMenu popup() throws Exception {
        return fx(() -> {
            for (Window w : Window.getWindows()) {
                if (w instanceof ContextMenu m && m.isShowing() && "vlx-webview-context-menu".equals(m.getId())) return m;
            }
            return null;
        });
    }

    private static ContextMenu rightClick(int x, int y) throws Exception {
        for (int attempt = 0; attempt < 3; attempt++) {
            browser.focus();
            browser.sendMouseMove(x, y, 0).get(5, TimeUnit.SECONDS);
            browser.sendMousePress(x, y, MouseButton.RIGHT, 1, 0).get(5, TimeUnit.SECONDS);
            browser.sendMouseRelease(x, y, MouseButton.RIGHT, 1, 0).get(5, TimeUnit.SECONDS);
            for (int i = 0; i < 60; i++) {
                ContextMenu m = popup();
                if (m != null) return m;
                Thread.sleep(50);
            }
        }
        return null;
    }

    private static List<String> items(ContextMenu m) throws Exception {
        return fx(() -> {
            List<String> out = new ArrayList<>();
            for (MenuItem i : m.getItems()) out.add(i.getText() + (i.isDisable() ? "(disabled)" : ""));
            return out;
        });
    }

    private static void click(ContextMenu m, String text) throws Exception {
        fx(() -> {
            for (MenuItem i : m.getItems()) if (text.equals(i.getText())) { i.fire(); return null; }
            throw new IllegalStateException("no item " + text);
        });
    }

    public static void main(String[] args) throws Exception {
        CompletableFuture<Void> started = new CompletableFuture<>();
        Platform.startup(() -> { Platform.setImplicitExit(false); started.complete(null); });
        started.get(10, TimeUnit.SECONDS);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            byte[] bytes = ("<!doctype html><title>" + path + "</title><body style='margin:0'><p>page " + path
                    + "<textarea id=t style='position:absolute;left:10px;top:150px;width:200px;height:60px'>some text here</textarea>")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).build());
        Stage stage = fx(() -> {
            BrowserView view = BrowserView.newInstance(browser);
            Stage s = new Stage();
            s.setTitle("FxDefaultContextMenuAcceptance");
            s.setScene(new Scene(view, 440, 380));
            Screen target = Screen.getPrimary();
            for (Screen screen : Screen.getScreens()) if (!screen.equals(Screen.getPrimary())) { target = screen; break; }
            Rectangle2D bounds = target.getVisualBounds();
            s.setX(bounds.getMinX() + (bounds.getWidth() - 440) / 2);
            s.setY(bounds.getMinY() + (bounds.getHeight() - 380) / 2);
            s.show();
            return s;
        });
        BrowserView view = (BrowserView) stage.getScene().getRoot();
        try {
            browser.set(ShowContextMenuCallback.class, new DefaultShowContextMenuCallback(view));
            browser.navigation().loadUrlAndWait(base + "/a");
            browser.navigation().loadUrlAndWait(base + "/b");
            Thread.sleep(300);

            ContextMenu menu = rightClick(60, 40);
            check("a right click on the page opens the menu", menu != null);
            List<String> pageItems = items(menu);
            System.out.println("OBSERVED page menu " + pageItems);
            check("page menu: Back enabled, Forward disabled, Reload", pageItems.equals(List.of("Back", "Forward(disabled)", "Reload")));
            ContextMenu shown = menu;
            Point2D expected = fx(() -> view.localToScreen(60, 40));
            Point2D actual = fx(() -> new Point2D(shown.getAnchorX(), shown.getAnchorY()));
            System.out.println("OBSERVED menu anchor " + actual + " expected " + expected);
            check("the menu opens where the click was", Math.abs(actual.getX() - expected.getX()) <= 2 && Math.abs(actual.getY() - expected.getY()) <= 2);
            click(menu, "Back");
            check("Back goes back", waitFor(() -> browser.url().endsWith("/a"), 5000));
            check("the menu closes after a choice", popup() == null);

            menu = rightClick(60, 40);
            System.out.println("OBSERVED second menu " + (menu == null ? "none" : items(menu)));
            check("after a choice the next right click opens a menu again", menu != null && items(menu).equals(List.of("Back", "Forward", "Reload")));
            click(menu, "Forward");
            check("Forward goes forward", waitFor(() -> browser.url().endsWith("/b"), 5000));

            menu = rightClick(100, 180);
            List<String> editItems = items(menu);
            System.out.println("OBSERVED editable menu " + editItems);
            check("editable menu: Cut, Copy, Paste, Select All", editItems.equals(List.of("Cut", "Copy", "Paste", "Select All")));
            click(menu, "Select All");
            check("Select All selects the text box content", waitFor(() -> js("(function(){var t=document.getElementById('t');"
                    + "return t.selectionStart + ',' + t.selectionEnd;})()").equals("0,14"), 3000));
        } finally {
            fx(() -> { stage.close(); return null; });
            browser.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
        System.exit(0);
    }
}
