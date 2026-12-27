package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.swing.BrowserView;
import io.vlinx.webview.swing.graphics.BitmapImage;
import java.awt.Component;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;

/** Swing BrowserView: newInstance/getBrowser, visibility reaching the page, enablement gating input, focus, and BitmapImage. */
public final class SwingBrowserViewAcceptance {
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

    private static void edt(Runnable task) throws Exception {
        SwingUtilities.invokeAndWait(task);
    }

    /** A synthetic Swing click on the rendering child, the way a real mouse click would arrive. */
    private static void swingClick(Component target, int x, int y) throws Exception {
        edt(() -> {
            long now = System.currentTimeMillis();
            target.dispatchEvent(new MouseEvent(target, MouseEvent.MOUSE_PRESSED, now, InputEvent.BUTTON1_DOWN_MASK, x, y, 1, false, MouseEvent.BUTTON1));
            target.dispatchEvent(new MouseEvent(target, MouseEvent.MOUSE_RELEASED, now + 20, 0, x, y, 1, false, MouseEvent.BUTTON1));
            target.dispatchEvent(new MouseEvent(target, MouseEvent.MOUSE_CLICKED, now + 20, 0, x, y, 1, false, MouseEvent.BUTTON1));
        });
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] bytes = ("<!doctype html><body style='margin:0;background:#f00;height:100vh'>"
                    + "<script>window.clicks=0; addEventListener('mousedown', () => window.clicks++);"
                    + "window.states=[]; document.addEventListener('visibilitychange', () => states.push(document.visibilityState));</script>")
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
        AtomicReference<BrowserView> holder = new AtomicReference<>();
        JFrame[] frame = new JFrame[1];
        edt(() -> {
            holder.set(BrowserView.newInstance(browser));
            frame[0] = new JFrame("SwingBrowserViewAcceptance");
            frame[0].add(holder.get());
            frame[0].setSize(440, 380);
            GraphicsEnvironment env = GraphicsEnvironment.getLocalGraphicsEnvironment();
            GraphicsDevice target = env.getDefaultScreenDevice();
            for (GraphicsDevice device : env.getScreenDevices()) if (device != env.getDefaultScreenDevice()) { target = device; break; }
            Rectangle bounds = target.getDefaultConfiguration().getBounds();
            frame[0].setLocation(bounds.x + (bounds.width - 440) / 2, bounds.y + (bounds.height - 380) / 2);
            frame[0].setVisible(true);
        });
        BrowserView view = holder.get();
        Component panel = view.getComponent(0);
        try {
            check("newInstance / getBrowser", view.getBrowser() == browser);
            browser.navigation().loadUrlAndWait(base + "/");
            Thread.sleep(500);

            // visibility
            check("a shown view: the page is visible", js("document.visibilityState").equals("visible"));
            edt(() -> view.setVisible(false));
            check("setVisible(false): the page becomes hidden", waitFor(() -> js("document.visibilityState").equals("hidden"), 3000));
            edt(() -> view.setVisible(true));
            check("setVisible(true): the page becomes visible again", waitFor(() -> js("document.visibilityState").equals("visible"), 3000));
            System.out.println("OBSERVED visibility changes " + js("JSON.stringify(window.states)"));

            // enablement gates input
            swingClick(panel, 50, 50);
            boolean enabledClick = waitFor(() -> js("String(window.clicks)").equals("1"), 3000);
            edt(() -> view.setEnabled(false));
            swingClick(panel, 50, 50);
            Thread.sleep(800);
            String disabledClicks = js("String(window.clicks)");
            edt(() -> view.setEnabled(true));
            swingClick(panel, 50, 50);
            boolean reenabledClick = waitFor(() -> js("String(window.clicks)").equals("2"), 3000);
            System.out.println("OBSERVED clicks enabled=" + enabledClick + " disabled=" + disabledClicks + " re-enabled=" + reenabledClick);
            check("setEnabled(false): clicks no longer reach the page; setEnabled(true) restores them",
                    enabledClick && disabledClicks.equals("1") && reenabledClick && view.isEnabled() && panel.isEnabled());

            // Focus requests are not checked: macOS does not let a background test process take window focus
            // from the app the user is working in, and forcing activation would steal it.

            // BitmapImage
            BufferedImage image = BitmapImage.toToolkit(browser.bitmap());
            int argb = image.getRGB(image.getWidth() / 2, image.getHeight() / 2);
            System.out.printf("OBSERVED BitmapImage %dx%d center=%08x%n", image.getWidth(), image.getHeight(), argb);
            check("BitmapImage.toToolkit: a BufferedImage of the rendered page", image.getWidth() == browser.bitmap().width()
                    && (argb & 0xFFFFFF) == 0xFF0000);
        } finally {
            edt(() -> frame[0].dispose());
            browser.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
        System.exit(0);
    }
}
