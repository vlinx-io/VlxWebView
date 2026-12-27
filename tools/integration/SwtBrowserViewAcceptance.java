package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.swt.BrowserView;
import io.vlinx.webview.swt.graphics.BitmapImage;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Monitor;
import org.eclipse.swt.widgets.Shell;

/** SWT BrowserView: factory, size and bounds reaching the page viewport, computeSize, visibility reaching the page, BitmapImage. Run with -XstartOnFirstThread. */
public final class SwtBrowserViewAcceptance {
    private static int checks;
    private static Browser browser;
    private static Display display;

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

    private static void run(BrowserView view, String base) throws Exception {
        check("newInstance / getBrowser", ui(view::getBrowser) == browser);
        browser.navigation().loadUrlAndWait(base + "/");

        display.syncExec(() -> view.setSize(300, 200));
        check("setSize: the page viewport follows", waitFor(() -> js("innerWidth + 'x' + innerHeight").equals("300x200"), 5000));
        check("computeSize answers the last size, ignoring hints", ui(() -> view.computeSize(SWT.DEFAULT, SWT.DEFAULT, false)).equals(new Point(300, 200))
                && ui(() -> view.computeSize(500, 400, true)).equals(new Point(300, 200)));
        display.syncExec(() -> view.setBounds(10, 10, 320, 220));
        check("setBounds(int...): position and viewport", waitFor(() -> js("innerWidth + 'x' + innerHeight").equals("320x220"), 5000)
                && ui(view::getBounds).equals(new Rectangle(10, 10, 320, 220)));
        display.syncExec(() -> view.setBounds(new Rectangle(0, 0, 340, 240)));
        check("setBounds(Rectangle): position and viewport", waitFor(() -> js("innerWidth + 'x' + innerHeight").equals("340x240"), 5000)
                && ui(view::getBounds).equals(new Rectangle(0, 0, 340, 240)) && ui(() -> view.computeSize(SWT.DEFAULT, SWT.DEFAULT, false)).equals(new Point(340, 240)));

        display.syncExec(() -> view.setVisible(false));
        check("setVisible(false): the page becomes hidden", waitFor(() -> js("document.visibilityState").equals("hidden"), 3000));
        display.syncExec(() -> view.setVisible(true));
        check("setVisible(true): the page becomes visible again", waitFor(() -> js("document.visibilityState").equals("visible"), 3000));

        // Right after switching from hidden back to visible, the engine must paint a fresh frame; wait up to 5 seconds.
        AtomicReference<String> pixel = new AtomicReference<>();
        AtomicReference<io.vlinx.webview.ui.Bitmap> last = new AtomicReference<>();
        waitFor(() -> {
            var bitmap = browser.bitmap();
            last.set(bitmap);
            display.syncExec(() -> {
                Image image = BitmapImage.toToolkit(display, bitmap);
                ImageData data = image.getImageData();
                RGB rgb = data.palette.getRGB(data.getPixel(data.width / 2, data.height / 2));
                pixel.set(data.width + "x" + data.height + " " + rgb.red + "," + rgb.green + "," + rgb.blue);
                image.dispose();
            });
            return pixel.get().endsWith(" 255,0,0");
        }, 5000);
        var bitmap = last.get();
        System.out.println("OBSERVED BitmapImage " + pixel.get() + " bitmap " + bitmap.width() + "x" + bitmap.height());
        check("BitmapImage.toToolkit: an SWT image of the rendered page", pixel.get().equals(bitmap.width() + "x" + bitmap.height() + " 255,0,0"));
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] bytes = "<!doctype html><body style='margin:0;background:#f00;height:100vh'>".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        display = new Display();
        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).build());
        Shell shell = new Shell(display);
        shell.setText("SwtBrowserViewAcceptance");
        shell.setLayout(null);
        BrowserView view = BrowserView.newInstance(shell, browser);
        shell.setSize(440, 380);
        Monitor target = display.getPrimaryMonitor();
        for (Monitor monitor : display.getMonitors()) if (!monitor.equals(display.getPrimaryMonitor())) { target = monitor; break; }
        Rectangle bounds = target.getClientArea();
        shell.setLocation(bounds.x + (bounds.width - 440) / 2, bounds.y + (bounds.height - 380) / 2);
        shell.open();

        CompletableFuture<Void> done = new CompletableFuture<>();
        Thread worker = new Thread(() -> {
            try { run(view, base); done.complete(null); } catch (Throwable e) { done.completeExceptionally(e); } finally { display.wake(); }
        }, "test");
        worker.start();
        while (!done.isDone()) {
            if (!display.readAndDispatch()) display.sleep();
        }
        shell.dispose();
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
