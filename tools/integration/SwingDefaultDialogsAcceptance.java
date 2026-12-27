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
import io.vlinx.webview.swing.BrowserView;
import io.vlinx.webview.swing.callback.DefaultAlertCallback;
import io.vlinx.webview.swing.callback.DefaultBeforeUnloadCallback;
import io.vlinx.webview.swing.callback.DefaultConfirmCallback;
import io.vlinx.webview.swing.callback.DefaultOpenExternalAppCallback;
import io.vlinx.webview.swing.callback.DefaultPromptCallback;
import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.Window;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.swing.AbstractButton;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;

/** The Swing Default*Callback dialogs for page dialogs, driven through a real window on the secondary display. */
public final class SwingDefaultDialogsAcceptance {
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

    /** The visible default dialog, if any. */
    private static JDialog dialog() {
        for (Window window : Window.getWindows()) {
            if (window instanceof JDialog d && d.isShowing() && "vlx-webview-default-dialog".equals(d.getName())) return d;
        }
        return null;
    }

    private static <T extends Component> List<T> find(Container root, Class<T> type) {
        List<T> out = new ArrayList<>();
        for (Component c : root.getComponents()) {
            if (type.isInstance(c)) out.add(type.cast(c));
            if (c instanceof Container inner) out.addAll(find(inner, type));
        }
        return out;
    }

    private static List<String> buttons(JDialog d) {
        return find(d.getContentPane(), AbstractButton.class).stream().map(AbstractButton::getText).toList();
    }

    private static void click(JDialog d, String text) throws Exception {
        SwingUtilities.invokeAndWait(() -> find(d.getContentPane(), AbstractButton.class).stream()
                .filter(b -> text.equals(b.getText())).findFirst().orElseThrow().doClick());
    }

    private static void clickAt(int x, int y) throws Exception {
        browser.sendMouseMove(x, y, 0).get(5, TimeUnit.SECONDS);
        browser.sendMousePress(x, y, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
        browser.sendMouseRelease(x, y, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
    }

    private static JDialog awaitDialog() throws Exception {
        waitFor(() -> dialog() != null, 8000);
        return dialog();
    }

    private static boolean onSecondaryDisplay(Window window) {
        GraphicsEnvironment env = GraphicsEnvironment.getLocalGraphicsEnvironment();
        GraphicsDevice[] devices = env.getScreenDevices();
        if (devices.length < 2) return true;
        GraphicsDevice primary = env.getDefaultScreenDevice();
        for (GraphicsDevice device : devices) {
            if (device != primary && device.getDefaultConfiguration().getBounds().contains(window.getBounds().getLocation())) return true;
        }
        return false;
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
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(480, 320).build());
        BrowserView[] holder = new BrowserView[1];
        JFrame[] frame = new JFrame[1];
        SwingUtilities.invokeAndWait(() -> {
            holder[0] = BrowserView.newInstance(browser);
            frame[0] = new JFrame("SwingDefaultDialogsAcceptance");
            frame[0].add(holder[0]);
            frame[0].setSize(520, 400);
            GraphicsEnvironment env = GraphicsEnvironment.getLocalGraphicsEnvironment();
            GraphicsDevice target = env.getDefaultScreenDevice();
            for (GraphicsDevice device : env.getScreenDevices()) if (device != env.getDefaultScreenDevice()) { target = device; break; }
            Rectangle bounds = target.getDefaultConfiguration().getBounds();
            frame[0].setLocation(bounds.x + (bounds.width - 520) / 2, bounds.y + (bounds.height - 400) / 2);
            frame[0].setVisible(true);
        });
        BrowserView view = holder[0];
        try {
            browser.set(AlertCallback.class, new DefaultAlertCallback(view));
            browser.set(ConfirmCallback.class, new DefaultConfirmCallback(view));
            browser.set(PromptCallback.class, new DefaultPromptCallback(view));
            browser.set(BeforeUnloadCallback.class, new DefaultBeforeUnloadCallback(view));
            browser.set(OpenExternalAppCallback.class, new DefaultOpenExternalAppCallback(view));
            browser.navigation().loadUrlAndWait(base + "/page");

            // alert
            js("setTimeout(() => { alert('hello from the page'); window.r = 'after alert'; }, 0); true");
            JDialog d = awaitDialog();
            check("alert: a dialog opens with the page's title, message and OK text", d != null
                    && d.getTitle().equals("127.0.0.1:" + server.getAddress().getPort() + " says") && buttons(d).equals(List.of("OK"))
                    && find(d.getContentPane(), java.awt.Component.class).stream().anyMatch(c -> c instanceof javax.swing.JLabel l && "hello from the page".equals(l.getText())));
            System.out.println("OBSERVED alert title=" + d.getTitle() + " buttons=" + buttons(d) + " secondary=" + onSecondaryDisplay(d));
            check("the dialog sits on the secondary display (or the only display) and is owned by the view's window",
                    onSecondaryDisplay(d) && d.getOwner() == frame[0]);
            click(d, "OK");
            check("alert: OK lets the page continue", waitFor(() -> js("String(window.r)").equals("after alert"), 3000));

            // confirm
            js("setTimeout(() => { window.c = confirm('sure?'); }, 0); true");
            d = awaitDialog();
            System.out.println("OBSERVED confirm buttons=" + buttons(d));
            check("confirm: OK and Cancel buttons", buttons(d).equals(List.of("OK", "Cancel")));
            click(d, "Cancel");
            check("confirm: Cancel answers false", waitFor(() -> js("String(window.c)").equals("false"), 3000));
            js("setTimeout(() => { window.c = confirm('sure?'); }, 0); true");
            click(awaitDialog(), "OK");
            check("confirm: OK answers true", waitFor(() -> js("String(window.c)").equals("true"), 3000));

            // prompt
            js("setTimeout(() => { window.p = prompt('name?', 'default text'); }, 0); true");
            d = awaitDialog();
            JTextField field = find(d.getContentPane(), JTextField.class).get(0);
            check("prompt: the field starts with the page's default text", field.getText().equals("default text"));
            JDialog promptDialog = d;
            SwingUtilities.invokeAndWait(() -> field.setText("typed answer"));
            click(promptDialog, "OK");
            check("prompt: OK answers the typed text", waitFor(() -> js("String(window.p)").equals("typed answer"), 3000));
            js("setTimeout(() => { window.p = prompt('name?', 'x'); }, 0); true");
            click(awaitDialog(), "Cancel");
            check("prompt: Cancel answers null", waitFor(() -> js("String(window.p)").equals("null"), 3000));

            // beforeunload
            browser.navigation().loadUrlAndWait(base + "/unload");
            browser.focus();
            browser.sendMouseMove(40, 20, 0).get(5, TimeUnit.SECONDS);
            browser.sendMousePress(40, 20, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
            browser.sendMouseRelease(40, 20, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
            Thread.sleep(300);
            browser.navigation().loadUrl(base + "/away");
            d = awaitDialog();
            System.out.println("OBSERVED beforeunload title=" + (d == null ? "-" : d.getTitle() + " buttons=" + buttons(d)));
            check("beforeunload: Leave and Cancel buttons", d != null && buttons(d).equals(List.of("Leave", "Cancel")));
            click(d, "Cancel");
            Thread.sleep(800);
            check("beforeunload: Cancel stays on the page", browser.url().endsWith("/unload"));
            browser.navigation().loadUrl(base + "/away2");
            click(awaitDialog(), "Leave");
            check("beforeunload: Leave navigates away", waitFor(() -> browser.url().endsWith("/away2"), 5000));

            // open external app: only Cancel is clicked, so no application is launched
            browser.navigation().loadUrlAndWait(base + "/mail");
            js("document.getElementById('mail').click(); true");
            d = awaitDialog();
            System.out.println("OBSERVED external app title=" + (d == null ? "-" : d.getTitle() + " buttons=" + buttons(d)));
            check("open external app: the dialog offers to open the app or cancel", d != null && buttons(d).size() == 2
                    && buttons(d).get(1).equals("Cancel") && buttons(d).get(0).startsWith("Open"));
            click(d, "Cancel");
            check("open external app: Cancel closes the dialog", waitFor(() -> dialog() == null, 3000));

            // form repost: reloading a page that came from a POST asks first
            browser.set(io.vlinx.webview.browser.callback.BeforeFormRepostCallback.class,
                    new io.vlinx.webview.swing.callback.DefaultBeforeFormRepostCallback(view));
            browser.navigation().loadUrlAndWait(base + "/page");
            js("var f = document.createElement('form'); f.method = 'post'; f.action = '/posted'; document.body.appendChild(f); f.submit(); true");
            check("form repost: the form was posted once", waitFor(() -> POSTS.get() == 1, 5000));
            Thread.sleep(500);
            browser.navigation().reloadAndCheckForRepost();
            d = awaitDialog();
            System.out.println("OBSERVED repost title=" + (d == null ? "-" : d.getTitle() + " buttons=" + buttons(d)));
            check("form repost: the dialog has the engine's title and Continue / Cancel", d != null
                    && d.getTitle().equals("Confirm Form Resubmission") && buttons(d).equals(List.of("Continue", "Cancel"))
                    && onSecondaryDisplay(d) && d.getOwner() == frame[0]);
            click(d, "Cancel");
            Thread.sleep(1500);
            check("form repost: Cancel does not post again", POSTS.get() == 1);
            browser.navigation().reloadAndCheckForRepost();
            click(awaitDialog(), "Continue");
            check("form repost: Continue posts again", waitFor(() -> POSTS.get() == 2, 5000));

            // colour input: the Swing colour chooser, starting at the input's colour
            browser.set(io.vlinx.webview.browser.callback.SelectColorCallback.class,
                    new io.vlinx.webview.swing.callback.DefaultSelectColorCallback(view));
            browser.navigation().loadUrlAndWait("data:text/html,<body style=margin:0><input id=c type=color value=%23112233"
                    + " style='display:block;width:200px;height:40px'><script>window.ev=[];c.addEventListener('change',()=>ev.push('change'))</script>");
            clickAt(60, 20);
            d = awaitDialog();
            javax.swing.JColorChooser chooser = d == null ? null : find(d.getContentPane(), javax.swing.JColorChooser.class).get(0);
            List<String> colourButtons = d == null ? List.of() : buttons(d);
            System.out.println("OBSERVED colour title=" + (d == null ? "-" : d.getTitle() + " buttons="
                    + colourButtons.subList(colourButtons.size() - 2, colourButtons.size())
                    + " start=" + Integer.toHexString(chooser.getColor().getRGB())));
            check("colour: a colour chooser with OK / Cancel opens on the secondary display, starting at the input's colour",
                    d != null && colourButtons.subList(colourButtons.size() - 2, colourButtons.size()).equals(List.of("OK", "Cancel"))
                    && chooser.getColor().getRGB() == 0xFF112233 && onSecondaryDisplay(d) && d.getOwner() == frame[0]);
            JDialog colourDialog = d;
            SwingUtilities.invokeAndWait(() -> chooser.setColor(new java.awt.Color(0x33, 0x66, 0x99)));
            click(colourDialog, "OK");
            check("colour: OK puts the chosen colour into the input and fires change",
                    waitFor(() -> js("c.value + '|' + ev.join(',')").equals("#336699|change"), 5000));
            clickAt(60, 20);
            click(awaitDialog(), "Cancel");
            Thread.sleep(800);
            check("colour: Cancel leaves the input as it was", js("c.value + '|' + ev.join(',')").equals("#336699|change"));
        } finally {
            SwingUtilities.invokeAndWait(() -> frame[0].dispose());
            browser.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
        System.exit(0);
    }
}
