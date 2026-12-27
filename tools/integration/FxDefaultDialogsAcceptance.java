package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.MouseButton;
import io.vlinx.webview.browser.callback.AlertCallback;
import io.vlinx.webview.browser.callback.BeforeUnloadCallback;
import io.vlinx.webview.browser.callback.ConfirmCallback;
import io.vlinx.webview.browser.callback.OpenExternalAppCallback;
import io.vlinx.webview.browser.callback.PromptCallback;
import io.vlinx.webview.javafx.BrowserView;
import io.vlinx.webview.javafx.callback.DefaultAlertCallback;
import io.vlinx.webview.javafx.callback.DefaultBeforeUnloadCallback;
import io.vlinx.webview.javafx.callback.DefaultConfirmCallback;
import io.vlinx.webview.javafx.callback.DefaultOpenExternalAppCallback;
import io.vlinx.webview.javafx.callback.DefaultPromptCallback;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javafx.application.Platform;
import javafx.geometry.Rectangle2D;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.DialogPane;
import javafx.scene.control.TextField;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.Window;

/** The JavaFX Default*Callback dialogs for page dialogs, driven through a real window on the secondary display. */
public final class FxDefaultDialogsAcceptance {
    private static int checks;
    private static Browser browser;
    private static final java.util.concurrent.atomic.AtomicInteger POSTS = new java.util.concurrent.atomic.AtomicInteger();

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

    /** The visible default dialog pane, if any. */
    private static DialogPane pane() throws Exception {
        return fx(() -> {
            for (Window window : Window.getWindows()) {
                if (window.isShowing() && window.getScene() != null && window.getScene().getRoot() instanceof DialogPane p
                        && "vlx-webview-default-dialog".equals(p.getId())) return p;
            }
            return null;
        });
    }

    private static DialogPane awaitPane() throws Exception {
        for (int i = 0; i < 160; i++) {
            DialogPane p = pane();
            if (p != null) return p;
            Thread.sleep(50);
        }
        return null;
    }

    private static List<String> buttons(DialogPane p) throws Exception {
        return fx(() -> {
            List<String> out = new ArrayList<>();
            for (ButtonType type : p.getButtonTypes()) out.add(((Button) p.lookupButton(type)).getText());
            return out;
        });
    }

    private static String title(DialogPane p) throws Exception {
        return fx(() -> ((Stage) p.getScene().getWindow()).getTitle());
    }

    private static void click(DialogPane p, String text) throws Exception {
        fx(() -> {
            for (ButtonType type : p.getButtonTypes()) {
                Button button = (Button) p.lookupButton(type);
                if (text.equals(button.getText())) { button.fire(); return null; }
            }
            throw new IllegalStateException("no button " + text);
        });
    }

    public static void main(String[] args) throws Exception {
        CompletableFuture<Void> started = new CompletableFuture<>();
        Platform.startup(() -> { Platform.setImplicitExit(false); started.complete(null); });
        started.get(10, TimeUnit.SECONDS);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            if ("POST".equals(exchange.getRequestMethod())) POSTS.incrementAndGet();
            String path = exchange.getRequestURI().getPath();
            String body = path.equals("/unload")
                    ? "<!doctype html><p>unload page<script>addEventListener('beforeunload', e => { e.preventDefault(); e.returnValue = ''; })</script>"
                    : "<!doctype html><title>" + path + "</title><p>page " + path + "<a id=mail href='mailto:someone@example.invalid'>mail</a>";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(480, 320).build());
        Stage stage = fx(() -> {
            BrowserView view = BrowserView.newInstance(browser);
            Stage s = new Stage();
            s.setTitle("FxDefaultDialogsAcceptance");
            s.setScene(new Scene(view, 520, 400));
            Screen target = Screen.getPrimary();
            for (Screen screen : Screen.getScreens()) if (!screen.equals(Screen.getPrimary())) { target = screen; break; }
            Rectangle2D bounds = target.getVisualBounds();
            s.setX(bounds.getMinX() + (bounds.getWidth() - 520) / 2);
            s.setY(bounds.getMinY() + (bounds.getHeight() - 400) / 2);
            s.show();
            return s;
        });
        BrowserView view = (BrowserView) stage.getScene().getRoot();
        try {
            browser.set(AlertCallback.class, new DefaultAlertCallback(view));
            browser.set(ConfirmCallback.class, new DefaultConfirmCallback(view));
            browser.set(PromptCallback.class, new DefaultPromptCallback(view));
            browser.set(BeforeUnloadCallback.class, new DefaultBeforeUnloadCallback(view));
            browser.set(OpenExternalAppCallback.class, new DefaultOpenExternalAppCallback(view));
            browser.navigation().loadUrlAndWait(base + "/page");

            js("setTimeout(() => { alert('hello from the page'); window.r = 'after alert'; }, 0); true");
            DialogPane p = awaitPane();
            String alertTitle = p == null ? "-" : title(p);
            DialogPane alertPane = p;
            boolean onSecondary = p != null && fx(() -> {
                Window w = alertPane.getScene().getWindow();
                Screen primary = Screen.getPrimary();
                if (Screen.getScreens().size() < 2) return true;
                return !primary.getBounds().contains(w.getX() + 1, w.getY() + 1);
            });
            System.out.println("OBSERVED alert title=" + alertTitle + " buttons=" + (p == null ? "-" : buttons(p)) + " secondary=" + onSecondary);
            check("alert: a dialog opens with the page's title, message and OK text", p != null
                    && alertTitle.equals("127.0.0.1:" + server.getAddress().getPort() + " says") && buttons(p).equals(List.of("OK"))
                    && fx(() -> "hello from the page".equals(alertPane.getContentText())));
            check("the dialog sits on the secondary display (or the only display) and is owned by the view's window",
                    onSecondary && fx(() -> ((Stage) alertPane.getScene().getWindow()).getOwner() == stage));
            click(p, "OK");
            check("alert: OK lets the page continue", waitFor(() -> js("String(window.r)").equals("after alert"), 3000));

            js("setTimeout(() => { window.c = confirm('sure?'); }, 0); true");
            p = awaitPane();
            check("confirm: OK and Cancel buttons", buttons(p).equals(List.of("OK", "Cancel")));
            click(p, "Cancel");
            check("confirm: Cancel answers false", waitFor(() -> js("String(window.c)").equals("false"), 3000));
            js("setTimeout(() => { window.c = confirm('sure?'); }, 0); true");
            click(awaitPane(), "OK");
            check("confirm: OK answers true", waitFor(() -> js("String(window.c)").equals("true"), 3000));

            js("setTimeout(() => { window.p = prompt('name?', 'default text'); }, 0); true");
            p = awaitPane();
            DialogPane promptPane = p;
            TextField field = fx(() -> (TextField) promptPane.lookup("#vlx-webview-prompt-text"));
            check("prompt: the field starts with the page's default text", fx(field::getText).equals("default text"));
            fx(() -> { field.setText("typed answer"); return null; });
            click(p, "OK");
            check("prompt: OK answers the typed text", waitFor(() -> js("String(window.p)").equals("typed answer"), 3000));
            js("setTimeout(() => { window.p = prompt('name?', 'x'); }, 0); true");
            click(awaitPane(), "Cancel");
            check("prompt: Cancel answers null", waitFor(() -> js("String(window.p)").equals("null"), 3000));

            browser.navigation().loadUrlAndWait(base + "/unload");
            browser.focus();
            browser.sendMouseMove(40, 20, 0).get(5, TimeUnit.SECONDS);
            browser.sendMousePress(40, 20, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
            browser.sendMouseRelease(40, 20, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
            Thread.sleep(300);
            browser.navigation().loadUrl(base + "/away");
            p = awaitPane();
            System.out.println("OBSERVED beforeunload title=" + (p == null ? "-" : title(p) + " buttons=" + buttons(p)));
            check("beforeunload: Leave and Cancel buttons", p != null && buttons(p).equals(List.of("Leave", "Cancel")));
            click(p, "Cancel");
            Thread.sleep(800);
            check("beforeunload: Cancel stays on the page", browser.url().endsWith("/unload"));
            browser.navigation().loadUrl(base + "/away2");
            click(awaitPane(), "Leave");
            check("beforeunload: Leave navigates away", waitFor(() -> browser.url().endsWith("/away2"), 5000));

            browser.navigation().loadUrlAndWait(base + "/mail");
            js("document.getElementById('mail').click(); true");
            p = awaitPane();
            System.out.println("OBSERVED external app title=" + (p == null ? "-" : title(p) + " buttons=" + buttons(p)));
            check("open external app: the dialog offers to open the app or cancel", p != null && buttons(p).size() == 2
                    && buttons(p).get(1).equals("Cancel") && buttons(p).get(0).startsWith("Open"));
            click(p, "Cancel");
            check("open external app: Cancel closes the dialog", waitFor(() -> { try { return pane() == null; } catch (Exception e) { return false; } }, 3000));

            // form repost: reloading a page that came from a POST asks first
            browser.set(io.vlinx.webview.browser.callback.BeforeFormRepostCallback.class,
                    new io.vlinx.webview.javafx.callback.DefaultBeforeFormRepostCallback(view));
            browser.navigation().loadUrlAndWait(base + "/page");
            js("var f = document.createElement('form'); f.method = 'post'; f.action = '/posted'; document.body.appendChild(f); f.submit(); true");
            check("form repost: the form was posted once", waitFor(() -> POSTS.get() == 1, 5000));
            Thread.sleep(500);
            browser.navigation().reloadAndCheckForRepost();
            p = awaitPane();
            System.out.println("OBSERVED repost title=" + (p == null ? "-" : title(p) + " buttons=" + buttons(p)));
            check("form repost: the dialog has the engine's title and Continue / Cancel", p != null
                    && title(p).equals("Confirm Form Resubmission") && buttons(p).equals(List.of("Continue", "Cancel")));
            click(p, "Cancel");
            Thread.sleep(1500);
            check("form repost: Cancel does not post again", POSTS.get() == 1);
            browser.navigation().reloadAndCheckForRepost();
            click(awaitPane(), "Continue");
            check("form repost: Continue posts again", waitFor(() -> POSTS.get() == 2, 5000));

            // colour input: a dialog with a colour picker, starting at the input's colour
            browser.set(io.vlinx.webview.browser.callback.SelectColorCallback.class,
                    new io.vlinx.webview.javafx.callback.DefaultSelectColorCallback(view));
            browser.navigation().loadUrlAndWait("data:text/html,<body style=margin:0><input id=c type=color value=%23112233"
                    + " style='display:block;width:200px;height:40px'><script>window.ev=[];c.addEventListener('change',()=>ev.push('change'))</script>");
            browser.sendMouseMove(60, 20, 0).get(5, TimeUnit.SECONDS);
            browser.sendMousePress(60, 20, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
            browser.sendMouseRelease(60, 20, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
            p = awaitPane();
            DialogPane colourPane = p;
            javafx.scene.control.ColorPicker picker = p == null ? null
                    : fx(() -> (javafx.scene.control.ColorPicker) colourPane.lookup("#vlx-webview-color-picker"));
            String start = picker == null ? "-" : fx(() -> picker.getValue().toString());
            System.out.println("OBSERVED colour title=" + (p == null ? "-" : title(p) + " buttons=" + buttons(p) + " start=" + start));
            check("colour: a dialog with a colour picker and OK / Cancel, starting at the input's colour", p != null
                    && title(p).equals("Select Color") && buttons(p).equals(List.of("OK", "Cancel")) && start.equals("0x112233ff"));
            fx(() -> { picker.setValue(javafx.scene.paint.Color.rgb(0x33, 0x66, 0x99)); return null; });
            click(p, "OK");
            check("colour: OK puts the chosen colour into the input and fires change",
                    waitFor(() -> js("c.value + '|' + ev.join(',')").equals("#336699|change"), 5000));
            browser.sendMousePress(60, 20, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
            browser.sendMouseRelease(60, 20, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
            click(awaitPane(), "Cancel");
            Thread.sleep(800);
            check("colour: Cancel leaves the input as it was", js("c.value + '|' + ev.join(',')").equals("#336699|change"));
        } finally {
            fx(() -> { stage.close(); return null; });
            browser.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
        System.exit(0);
    }
}
