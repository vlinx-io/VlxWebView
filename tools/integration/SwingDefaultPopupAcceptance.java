package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.Engine;
import io.vlinx.webview.MouseButton;
import io.vlinx.webview.RenderingMode;
import io.vlinx.webview.browser.callback.OpenPopupCallback;
import io.vlinx.webview.swing.BrowserView;
import io.vlinx.webview.swing.callback.DefaultOpenPopupCallback;
import java.awt.Component;
import java.awt.Container;
import java.awt.Frame;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.event.WindowEvent;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;

/**
 * Swing DefaultOpenPopupCallback in an Engine, with the opener in a real window on the secondary display: a page's
 * window.open shows the popup browser in a new window (its view showing the popup browser), the content area has the
 * size window.open asked for (800x600 window when none was asked), the title follows the popup page, the window sits
 * on the opener's display; the popup calling window.close() closes the window, closing the window closes the popup
 * browser.
 */
public final class SwingDefaultPopupAcceptance {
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

    private static <T> T onEdt(java.util.concurrent.Callable<T> action) throws Exception {
        AtomicReference<T> result = new AtomicReference<>();
        AtomicReference<Exception> error = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            try { result.set(action.call()); } catch (Exception e) { error.set(e); }
        });
        if (error.get() != null) throw error.get();
        return result.get();
    }

    private static BrowserView viewIn(Container container) {
        for (Component child : container.getComponents()) {
            if (child instanceof BrowserView view) return view;
            if (child instanceof Container nested) {
                BrowserView found = viewIn(nested);
                if (found != null) return found;
            }
        }
        return null;
    }

    /** The visible window whose view shows this browser. */
    private static JFrame windowOf(Browser browser) throws Exception {
        return onEdt(() -> {
            for (Frame frame : Frame.getFrames()) {
                if (frame instanceof JFrame jframe && frame.isDisplayable()) {
                    BrowserView view = viewIn(jframe.getContentPane());
                    if (view != null && view.getBrowser() == browser) return jframe;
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
        JFrame[] openerFrame = new JFrame[1];
        try {
            Browser opener = engine.newBrowser();
            AtomicReference<OpenPopupCallback.Params> opened = new AtomicReference<>();
            DefaultOpenPopupCallback defaults = new DefaultOpenPopupCallback();
            opener.set(OpenPopupCallback.class, params -> { opened.set(params); return defaults.on(params); });
            SwingUtilities.invokeAndWait(() -> {
                BrowserView view = BrowserView.newInstance(opener);
                openerFrame[0] = new JFrame("SwingDefaultPopupAcceptance");
                openerFrame[0].add(view);
                openerFrame[0].setSize(460, 280);
                GraphicsEnvironment env = GraphicsEnvironment.getLocalGraphicsEnvironment();
                GraphicsDevice target = env.getDefaultScreenDevice();
                for (GraphicsDevice device : env.getScreenDevices()) if (device != env.getDefaultScreenDevice()) { target = device; break; }
                Rectangle bounds = target.getDefaultConfiguration().getBounds();
                openerFrame[0].setLocation(bounds.x + 80, bounds.y + 80);
                openerFrame[0].setVisible(true);
            });
            opener.navigation().loadUrlAndWait(page);
            Thread.sleep(500);

            click(opener, 100, 50);
            check("window.open with a size: the default callback is asked", waitFor(() -> opened.get() != null, 10000));
            Browser popup = opened.get().popupBrowser();
            check("the popup is shown in a new window whose view shows the popup browser",
                    waitFor(() -> { try { return windowOf(popup) != null; } catch (Exception e) { return false; } }, 5000));
            JFrame window = windowOf(popup);
            java.awt.Dimension content = onEdt(() -> window.getContentPane().getSize());
            System.out.println("OBSERVED content " + content.width + "x" + content.height + " at " + onEdt(window::getLocationOnScreen)
                    + " initialBounds " + opened.get().initialBounds());
            check("the content area has the size window.open asked for (320x240)", content.width == 320 && content.height == 240);
            check("the title follows the popup page's title", waitFor(() -> {
                try { return "popup page".equals(onEdt(window::getTitle)); } catch (Exception e) { return false; }
            }, 5000));
            check("the window is on the opener's display",
                    onEdt(() -> window.getGraphicsConfiguration().getDevice() == openerFrame[0].getGraphicsConfiguration().getDevice()));
            check("the popup page renders at that size", waitFor(() -> popup.frameBuffer().logicalWidth() == 320, 5000));

            popup.mainFrame().orElseThrow().executeJavaScriptAsync("window.close()");
            check("the popup calls window.close(): its window goes away",
                    waitFor(() -> !popup.isAlive() && onEdtSafe(() -> !window.isDisplayable()), 8000));

            opened.set(null);
            click(opener, 300, 50);
            check("window.open without a size: asked again", waitFor(() -> opened.get() != null, 10000));
            Browser plain = opened.get().popupBrowser();
            check("its window appears", waitFor(() -> { try { return windowOf(plain) != null; } catch (Exception e) { return false; } }, 5000));
            JFrame plainWindow = windowOf(plain);
            java.awt.Dimension size = onEdt(plainWindow::getSize);
            System.out.println("OBSERVED no-size window " + size.width + "x" + size.height + " initialBounds " + opened.get().initialBounds());
            if (opened.get().initialBounds().size().isEmpty()) {
                check("no size asked: the window is 800x600 (as 9.5.0)", size.width == 800 && size.height == 600);
            } else {
                check("the engine gave a size: the content area has it", onEdt(() -> plainWindow.getContentPane().getSize().width)
                        == opened.get().initialBounds().width());
            }
            SwingUtilities.invokeAndWait(() -> plainWindow.dispatchEvent(new WindowEvent(plainWindow, WindowEvent.WINDOW_CLOSING)));
            check("closing the window closes the popup browser", waitFor(() -> !plain.isAlive(), 8000));
        } finally {
            SwingUtilities.invokeAndWait(() -> { if (openerFrame[0] != null) openerFrame[0].dispose(); });
            engine.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
        System.exit(0);
    }

    private static boolean onEdtSafe(java.util.concurrent.Callable<Boolean> action) {
        try {
            return onEdt(action);
        } catch (Exception e) {
            return false;
        }
    }
}
