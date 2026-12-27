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
import io.vlinx.webview.swt.BrowserView;
import io.vlinx.webview.swt.callback.DefaultAlertCallback;
import io.vlinx.webview.swt.callback.DefaultBeforeUnloadCallback;
import io.vlinx.webview.swt.callback.DefaultConfirmCallback;
import io.vlinx.webview.swt.callback.DefaultOpenExternalAppCallback;
import io.vlinx.webview.swt.callback.DefaultPromptCallback;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Monitor;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;

/** The SWT Default*Callback dialogs for page dialogs, driven through a real window on the secondary display. Run with -XstartOnFirstThread. */
public final class SwtDefaultDialogsAcceptance {
    private static final String MARKER = "vlx-webview-default-dialog";
    private static int checks;
    private static Browser browser;
    private static final java.util.concurrent.atomic.AtomicInteger POSTS = new java.util.concurrent.atomic.AtomicInteger();
    private static Display display;
    private static Shell window;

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

    private static <T> T ui(java.util.function.Supplier<T> task) {
        AtomicReference<T> out = new AtomicReference<>();
        display.syncExec(() -> out.set(task.get()));
        return out.get();
    }

    private static Shell dialog() {
        return ui(() -> {
            for (Shell shell : window.getShells()) {
                if (!shell.isDisposed() && shell.isVisible() && Boolean.TRUE.equals(shell.getData(MARKER))) return shell;
            }
            return null;
        });
    }

    private static Shell awaitDialog() throws InterruptedException {
        waitFor(() -> dialog() != null, 8000);
        return dialog();
    }

    private static <T extends Control> List<T> find(Composite root, Class<T> type) {
        List<T> out = new ArrayList<>();
        for (Control c : root.getChildren()) {
            if (type.isInstance(c)) out.add(type.cast(c));
            if (c instanceof Composite inner) out.addAll(find(inner, type));
        }
        return out;
    }

    private static List<String> buttons(Shell d) {
        return ui(() -> find(d, Button.class).stream().map(Button::getText).toList());
    }

    private static void click(Shell d, String text) {
        display.syncExec(() -> {
            Button button = find(d, Button.class).stream().filter(b -> text.equals(b.getText())).findFirst().orElseThrow();
            button.notifyListeners(SWT.Selection, new Event());
        });
    }

    private static void run(String base, int port) throws Exception {
        BrowserView view = ui(() -> (BrowserView) window.getChildren()[0]);
        browser.set(AlertCallback.class, new DefaultAlertCallback(view));
        browser.set(ConfirmCallback.class, new DefaultConfirmCallback(view));
        browser.set(PromptCallback.class, new DefaultPromptCallback(view));
        browser.set(BeforeUnloadCallback.class, new DefaultBeforeUnloadCallback(view));
        browser.set(OpenExternalAppCallback.class, new DefaultOpenExternalAppCallback(view));
        browser.navigation().loadUrlAndWait(base + "/page");

        js("setTimeout(() => { alert('hello from the page'); window.r = 'after alert'; }, 0); true");
        final Shell alertDialog = awaitDialog();
        String title = alertDialog == null ? "-" : ui(alertDialog::getText);
        boolean onSecondary = alertDialog != null && ui(() -> {
            Monitor[] monitors = display.getMonitors();
            if (monitors.length < 2) return true;
            return !display.getPrimaryMonitor().getBounds().contains(alertDialog.getBounds().x + 1, alertDialog.getBounds().y + 1);
        });
        System.out.println("OBSERVED alert title=" + title + " buttons=" + (alertDialog == null ? "-" : buttons(alertDialog)) + " secondary=" + onSecondary);
        check("alert: a dialog opens with the page's title, message and OK text", alertDialog != null && title.equals("127.0.0.1:" + port + " says")
                && buttons(alertDialog).equals(List.of("OK")) && ui(() -> find(alertDialog, Label.class).stream().anyMatch(l -> "hello from the page".equals(l.getText()))));
        check("the dialog sits on the secondary display (or the only display) and belongs to the view's window",
                onSecondary && ui(() -> alertDialog.getParent() == window));
        Shell d = alertDialog;
        click(d, "OK");
        check("alert: OK lets the page continue", waitFor(() -> js("String(window.r)").equals("after alert"), 3000));

        js("setTimeout(() => { window.c = confirm('sure?'); }, 0); true");
        d = awaitDialog();
        check("confirm: OK and Cancel buttons", buttons(d).equals(List.of("OK", "Cancel")));
        click(d, "Cancel");
        check("confirm: Cancel answers false", waitFor(() -> js("String(window.c)").equals("false"), 3000));
        js("setTimeout(() => { window.c = confirm('sure?'); }, 0); true");
        click(awaitDialog(), "OK");
        check("confirm: OK answers true", waitFor(() -> js("String(window.c)").equals("true"), 3000));

        js("setTimeout(() => { window.p = prompt('name?', 'default text'); }, 0); true");
        Shell promptDialog = awaitDialog();
        Text field = ui(() -> find(promptDialog, Text.class).get(0));
        check("prompt: the field starts with the page's default text", ui(field::getText).equals("default text"));
        display.syncExec(() -> field.setText("typed answer"));
        click(promptDialog, "OK");
        check("prompt: OK answers the typed text", waitFor(() -> js("String(window.p)").equals("typed answer"), 3000));
        js("setTimeout(() => { window.p = prompt('name?', 'x'); }, 0); true");
        click(awaitDialog(), "Cancel");
        check("prompt: Cancel answers null", waitFor(() -> js("String(window.p)").equals("null"), 3000));

        browser.navigation().loadUrlAndWait(base + "/unload");
        browser.focus();
        browser.sendMouseMove(40, 20, 0).get(5, TimeUnit.SECONDS);
        browser.sendMousePress(40, 20, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
        browser.sendMouseRelease(40, 20, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
        Thread.sleep(300);
        browser.navigation().loadUrl(base + "/away");
        d = awaitDialog();
        System.out.println("OBSERVED beforeunload title=" + (d == null ? "-" : ui(d::getText) + " buttons=" + buttons(d)));
        check("beforeunload: Leave and Cancel buttons", d != null && buttons(d).equals(List.of("Leave", "Cancel")));
        click(d, "Cancel");
        Thread.sleep(800);
        check("beforeunload: Cancel stays on the page", browser.url().endsWith("/unload"));
        browser.navigation().loadUrl(base + "/away2");
        click(awaitDialog(), "Leave");
        check("beforeunload: Leave navigates away", waitFor(() -> browser.url().endsWith("/away2"), 5000));

        browser.navigation().loadUrlAndWait(base + "/mail");
        js("document.getElementById('mail').click(); true");
        d = awaitDialog();
        System.out.println("OBSERVED external app title=" + (d == null ? "-" : ui(d::getText) + " buttons=" + buttons(d)));
        check("open external app: the dialog offers to open the app or cancel", d != null && buttons(d).size() == 2
                && buttons(d).get(1).equals("Cancel") && buttons(d).get(0).startsWith("Open"));
        click(d, "Cancel");
        check("open external app: Cancel closes the dialog", waitFor(() -> dialog() == null, 3000));

        // form repost: reloading a page that came from a POST asks first
        browser.set(io.vlinx.webview.browser.callback.BeforeFormRepostCallback.class,
                new io.vlinx.webview.swt.callback.DefaultBeforeFormRepostCallback(view));
        browser.navigation().loadUrlAndWait(base + "/page");
        js("var f = document.createElement('form'); f.method = 'post'; f.action = '/posted'; document.body.appendChild(f); f.submit(); true");
        check("form repost: the form was posted once", waitFor(() -> POSTS.get() == 1, 5000));
        Thread.sleep(500);
        browser.navigation().reloadAndCheckForRepost();
        Shell repost = awaitDialog();
        System.out.println("OBSERVED repost title=" + (repost == null ? "-" : ui(repost::getText) + " buttons=" + buttons(repost)));
        check("form repost: the dialog has the engine's title and Continue / Cancel", repost != null
                && ui(repost::getText).equals("Confirm Form Resubmission") && buttons(repost).equals(List.of("Continue", "Cancel")));
        click(repost, "Cancel");
        Thread.sleep(1500);
        check("form repost: Cancel does not post again", POSTS.get() == 1);
        browser.navigation().reloadAndCheckForRepost();
        click(awaitDialog(), "Continue");
        check("form repost: Continue posts again", waitFor(() -> POSTS.get() == 2, 5000));
    }

    public static void main(String[] args) throws Exception {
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
        int port = server.getAddress().getPort();
        String base = "http://127.0.0.1:" + port;
        display = new Display();
        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(480, 320).build());
        window = new Shell(display);
        window.setText("SwtDefaultDialogsAcceptance");
        window.setLayout(new FillLayout());
        BrowserView.newInstance(window, browser);
        window.setSize(520, 400);
        Monitor target = display.getPrimaryMonitor();
        for (Monitor monitor : display.getMonitors()) if (!monitor.equals(display.getPrimaryMonitor())) { target = monitor; break; }
        Rectangle bounds = target.getClientArea();
        window.setLocation(bounds.x + (bounds.width - 520) / 2, bounds.y + (bounds.height - 400) / 2);
        window.open();

        CompletableFuture<Void> done = new CompletableFuture<>();
        Thread worker = new Thread(() -> {
            try {
                run(base, port);
                done.complete(null);
            } catch (Throwable e) {
                done.completeExceptionally(e);
            } finally {
                display.wake();
            }
        }, "test");
        worker.start();
        while (!done.isDone()) {
            if (!display.readAndDispatch()) display.sleep();
        }
        window.dispose();
        browser.close();
        server.stop(0);
        display.dispose();
        try {
            done.get();
        } catch (java.util.concurrent.ExecutionException e) {
            e.getCause().printStackTrace();
            System.exit(1);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
        System.exit(0);
    }
}
