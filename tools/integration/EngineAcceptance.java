package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.Engine;
import io.vlinx.webview.EngineOptions;
import io.vlinx.webview.RenderingMode;
import io.vlinx.webview.browser.event.BrowserClosed;
import io.vlinx.webview.ui.Bitmap;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

/**
 * Engine: one host process with several browsers. Two browsers in one engine navigate and paint independently, share the
 * engine's cookies and local storage, close one at a time without stopping the other; engine.close() closes the rest,
 * fires BrowserClosed and ends the host process. A second engine is a separate process with its own data.
 */
public final class EngineAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean throwsType(Class<? extends Throwable> type, Runnable action) {
        try { action.run(); return false; } catch (RuntimeException e) { return type.isInstance(e); }
    }

    private static boolean waitFor(BooleanSupplier condition, long millis) throws InterruptedException {
        long deadline = System.currentTimeMillis() + millis;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) return true;
            Thread.sleep(50);
        }
        return condition.getAsBoolean();
    }

    private static String js(Browser browser, String script) {
        Object value = browser.mainFrame().orElseThrow().executeJavaScript(script);
        return String.valueOf(value);
    }

    private static int rgbAt(Bitmap bitmap, int x, int y) {
        byte[] p = bitmap.pixels();
        int at = (y * bitmap.width() + x) * 4;
        return (p[at + 2] & 0xFF) << 16 | (p[at + 1] & 0xFF) << 8 | (p[at] & 0xFF);
    }

    private static boolean paints(Browser browser, int rgb) throws InterruptedException {
        return waitFor(() -> {
            try { return rgbAt(browser.bitmap(), 10, 10) == rgb; } catch (RuntimeException e) { return false; }
        }, 5000);
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] bytes = "<!doctype html><p>shared".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        String page = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
        try {
            // Windowed rendering exists on every platform; the engine's default mode carries into newBrowser()
            Engine windowedEngine = Engine.newInstance(RenderingMode.HARDWARE_ACCELERATED);
            Browser windowedBrowser = windowedEngine.newBrowser();
            check("newInstance(HARDWARE_ACCELERATED): browsers default to windowed",
                    windowedEngine.options().renderingMode() == RenderingMode.HARDWARE_ACCELERATED
                            && windowedBrowser.renderingMode() == RenderingMode.HARDWARE_ACCELERATED);
            windowedEngine.close();
            check("newInstance(null) -> NPE", throwsType(NullPointerException.class, () -> Engine.newInstance((EngineOptions) null)));

            Engine engine = Engine.newInstance(RenderingMode.OFF_SCREEN);
            long pid = engine.hostProcessId();
            Path directory = engine.directory();
            check("a new engine: running, no browsers yet, options read back", !engine.isClosed() && engine.browsers().isEmpty()
                    && engine.options().renderingMode() == RenderingMode.OFF_SCREEN && ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false));

            Browser first = engine.newBrowser();
            Browser second = engine.newBrowser(BrowserOptions.builder().hostExecutable(BrowserOptions.defaultHostExecutable())
                    .url("about:blank").size(400, 300).build());
            List<BrowserClosed> firstClosed = new CopyOnWriteArrayList<>();
            List<BrowserClosed> secondClosed = new CopyOnWriteArrayList<>();
            first.on(BrowserClosed.class, firstClosed::add);
            second.on(BrowserClosed.class, secondClosed::add);
            check("both browsers live in the engine's one host process", first.hostProcessId() == pid && second.hostProcessId() == pid
                    && first.engine() == engine && second.engine() == engine && engine.browsers().equals(List.of(first, second)));

            first.navigation().loadUrlAndWait("data:text/html,<title>one</title><body style='margin:0;background:%23f00'>");
            second.navigation().loadUrlAndWait("data:text/html,<title>two</title><body style='margin:0;background:%2300f'>");
            check("each navigates on its own", js(first, "document.title").equals("one") && js(second, "document.title").equals("two"));
            check("each paints its own frames: red in the first, blue in the second", paints(first, 0xFF0000) && paints(second, 0x0000FF)
                    && first.bitmap().width() != second.bitmap().width());

            first.navigation().loadUrlAndWait(page);
            js(first, "localStorage.setItem('k', 'from-first'); document.cookie = 'c=1; path=/'; 0");
            second.navigation().loadUrlAndWait(page);
            String seen = js(second, "String(localStorage.getItem('k')) + '|' + (document.cookie.indexOf('c=1') >= 0)");
            System.out.println("OBSERVED second browser sees: " + seen);
            check("the browsers share the engine's data: the second sees the first's local storage and cookie", seen.equals("from-first|true"));

            first.close();
            check("closing one browser: it gets BrowserClosed and leaves the engine", firstClosed.size() == 1 && first.isClosed()
                    && engine.browsers().equals(List.of(second)));
            check("the host process and the other browser keep running", ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false)
                    && js(second, "String(1 + 1)").equals("2"));

            Browser third = engine.newBrowser();
            third.navigation().loadUrlAndWait(page);
            check("a browser opened after another closed still sees the shared data", js(third, "String(localStorage.getItem('k'))").equals("from-first"));

            Engine other = Engine.newInstance(EngineOptions.newBuilder(RenderingMode.OFF_SCREEN).build());
            try {
                Browser apart = other.newBrowser();
                apart.navigation().loadUrlAndWait(page);
                check("another engine is another process with its own data", other.hostProcessId() != pid
                        && js(apart, "String(localStorage.getItem('k'))").equals("null"));
            } finally {
                other.close();
            }

            check("engine-level things cannot be set per browser", throwsType(IllegalArgumentException.class,
                    () -> engine.newBrowser(BrowserOptions.builder().hostExecutable(BrowserOptions.defaultHostExecutable()).jsObjectName("other").build()))
                    && closeWindowed(engine.newBrowser(RenderingMode.HARDWARE_ACCELERATED)));

            List<BrowserClosed> thirdClosed = new CopyOnWriteArrayList<>();
            third.on(BrowserClosed.class, thirdClosed::add);
            engine.close();
            check("engine.close(): every browser still open gets BrowserClosed", secondClosed.size() == 1 && thirdClosed.size() == 1
                    && second.isClosed() && third.isClosed() && engine.browsers().isEmpty() && engine.isClosed());
            check("engine.close(): the host process exits and the engine's temporary directory is removed",
                    waitFor(() -> !ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false), 5000) && goneSoon(directory));
            check("a closed engine opens no browsers", throwsType(IllegalStateException.class, engine::newBrowser));
            Browser alone = Browser.launch(BrowserOptions.builder().hostExecutable(BrowserOptions.defaultHostExecutable())
                    .url("about:blank").size(300, 200).build());
            try {
                check("a browser started on its own has no engine", alone.engine() == null);
            } finally {
                alone.close();
            }
            engine.close();
            check("close() again does nothing", engine.isClosed());
        } finally {
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }

    /** The directory is gone within ten seconds (on Windows files still mapped or open are removed in the background). */
    private static boolean goneSoon(java.nio.file.Path directory) throws InterruptedException {
        for (long until = System.currentTimeMillis() + 10_000; System.currentTimeMillis() < until; Thread.sleep(200)) {
            if (!java.nio.file.Files.exists(directory)) return true;
        }
        return !java.nio.file.Files.exists(directory);
    }

    /** A windowed browser in an off-screen engine reports its own mode. */
    private static boolean closeWindowed(Browser browser) {
        boolean windowed = browser.renderingMode() == RenderingMode.HARDWARE_ACCELERATED;
        browser.close();
        return windowed;
    }
}
