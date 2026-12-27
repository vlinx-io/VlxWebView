package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.Engine;
import io.vlinx.webview.MouseButton;
import io.vlinx.webview.RenderingMode;
import io.vlinx.webview.browser.callback.OpenPopupCallback;
import io.vlinx.webview.swt.BrowserView;
import io.vlinx.webview.swt.callback.DefaultOpenPopupCallback;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Monitor;
import org.eclipse.swt.widgets.Shell;

/**
 * SWT DefaultOpenPopupCallback(view) in an Engine, with the opener in a real shell on the secondary display: a page's
 * window.open shows the popup browser in a new shell (its view showing the popup browser) whose view has the size
 * window.open asked for, the title follows the popup page, the shell sits on the opener's monitor; the popup calling
 * window.close() disposes the shell, closing the shell closes the popup browser. Run with -XstartOnFirstThread.
 */
public final class SwtDefaultPopupAcceptance {
    private static int checks;
    private static Display display;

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

    private static <T> T ui(Supplier<T> action) {
        AtomicReference<T> result = new AtomicReference<>();
        display.syncExec(() -> result.set(action.get()));
        return result.get();
    }

    /** The open shell whose view shows this browser. */
    private static Shell shellOf(Browser browser) {
        return ui(() -> {
            for (Shell shell : display.getShells()) {
                if (shell.isDisposed()) continue;
                for (Control child : shell.getChildren()) {
                    if (child instanceof BrowserView view && view.getBrowser() == browser) return shell;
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

    private static Monitor monitorOf(Shell shell) {
        Rectangle bounds = shell.getBounds();
        for (Monitor monitor : display.getMonitors()) {
            if (monitor.getBounds().contains(bounds.x, bounds.y)) return monitor;
        }
        return null;
    }

    private static void run(Engine engine, String page, Shell[] openerShell) throws Exception {
        Browser opener = engine.newBrowser();
        AtomicReference<OpenPopupCallback.Params> opened = new AtomicReference<>();
        display.syncExec(() -> {
            openerShell[0] = new Shell(display);
            openerShell[0].setText("SwtDefaultPopupAcceptance");
            openerShell[0].setLayout(new FillLayout());
            BrowserView view = BrowserView.newInstance(openerShell[0], opener);
            DefaultOpenPopupCallback defaults = new DefaultOpenPopupCallback(view);
            opener.set(OpenPopupCallback.class, params -> { opened.set(params); return defaults.on(params); });
            Monitor target = display.getPrimaryMonitor();
            for (Monitor monitor : display.getMonitors()) if (!monitor.equals(display.getPrimaryMonitor())) { target = monitor; break; }
            Rectangle bounds = target.getBounds();
            openerShell[0].setBounds(bounds.x + 80, bounds.y + 80, 460, 280);
            openerShell[0].open();
        });
        opener.navigation().loadUrlAndWait(page);
        Thread.sleep(500);

        click(opener, 100, 50);
        check("window.open with a size: the default callback is asked", waitFor(() -> opened.get() != null, 10000));
        Browser popup = opened.get().popupBrowser();
        check("the popup is shown in a new shell whose view shows the popup browser", waitFor(() -> shellOf(popup) != null, 5000));
        Shell shell = shellOf(popup);
        String observed = ui(() -> shell.getChildren()[0].getSize() + " at " + shell.getLocation());
        System.out.println("OBSERVED view " + observed + " initialBounds " + opened.get().initialBounds());
        check("the view has the size window.open asked for (320x240)", ui(() -> {
            var size = shell.getChildren()[0].getSize();
            return size.x == 320 && size.y == 240;
        }));
        check("the title follows the popup page's title", waitFor(() -> "popup page".equals(ui(shell::getText)), 5000));
        check("the shell is on the opener's monitor", ui(() -> monitorOf(shell) != null && monitorOf(shell).equals(monitorOf(openerShell[0]))));
        check("the popup page renders at that size", waitFor(() -> popup.frameBuffer().logicalWidth() == 320, 5000));

        popup.mainFrame().orElseThrow().executeJavaScriptAsync("window.close()");
        check("the popup calls window.close(): its shell is disposed", waitFor(() -> !popup.isAlive() && ui(shell::isDisposed), 8000));

        opened.set(null);
        click(opener, 300, 50);
        check("a second window.open: asked again", waitFor(() -> opened.get() != null, 10000));
        Browser second = opened.get().popupBrowser();
        check("its shell appears", waitFor(() -> shellOf(second) != null, 5000));
        Shell secondShell = shellOf(second);
        display.syncExec(secondShell::close);
        check("closing the shell closes the popup browser", waitFor(() -> !second.isAlive(), 8000));
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String html = path.startsWith("/popup")
                    ? "<!doctype html><title>popup page</title><p>popup"
                    : "<!doctype html><title>opener</title><body style='margin:0'>"
                      + "<button style='width:200px;height:100px' onclick=\"window.open('/popup1', 'a', 'width=320,height=240,left=40,top=30')\">sized</button>"
                      + "<button style='width:200px;height:100px' onclick=\"window.open('/popup2', 'b')\">plain</button>";
            byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        String page = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
        display = new Display();
        Engine engine = Engine.newInstance(RenderingMode.OFF_SCREEN);
        Shell[] openerShell = new Shell[1];
        CompletableFuture<Void> done = new CompletableFuture<>();
        Thread worker = new Thread(() -> {
            try { run(engine, page, openerShell); done.complete(null); } catch (Throwable e) { done.completeExceptionally(e); }
            finally { display.wake(); }
        }, "test");
        worker.start();
        while (!done.isDone()) {
            if (!display.readAndDispatch()) display.sleep();
        }
        if (openerShell[0] != null && !openerShell[0].isDisposed()) openerShell[0].dispose();
        engine.close();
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
