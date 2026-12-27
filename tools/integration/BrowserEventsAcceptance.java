package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.MediaStreamType;
import io.vlinx.webview.browser.event.BrowserBecameResponsive;
import io.vlinx.webview.browser.event.BrowserBecameUnresponsive;
import io.vlinx.webview.browser.event.BrowserEvent;
import io.vlinx.webview.browser.event.ConsoleMessageReceived;
import io.vlinx.webview.browser.event.FrameCreated;
import io.vlinx.webview.browser.event.FrameDeleted;
import io.vlinx.webview.browser.event.MediaStreamCaptureStarted;
import io.vlinx.webview.browser.event.MediaStreamCaptureStopped;
import io.vlinx.webview.browser.event.StatusChanged;
import io.vlinx.webview.browser.event.TitleChanged;
import io.vlinx.webview.js.ConsoleMessage;
import io.vlinx.webview.js.ConsoleMessageLevel;
import io.vlinx.webview.navigation.Navigation;
import io.vlinx.webview.permission.callback.RequestPermissionCallback;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/** JxBrowser-shaped browser.event events via browser.on(...) on a real page. */
public final class BrowserEventsAcceptance {
    private static int checks;
    private static Browser browser;
    private static final List<BrowserEvent> typed = new CopyOnWriteArrayList<>();

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static Object js(String code) throws Exception {
        return browser.executeJavaScript(code).get(20, TimeUnit.SECONDS);
    }

    private static boolean waitFor(java.util.function.BooleanSupplier condition, int seconds) throws InterruptedException {
        for (int i = 0; i < seconds * 20; i++) {
            if (condition.getAsBoolean()) return true;
            Thread.sleep(50);
        }
        return condition.getAsBoolean();
    }

    @SuppressWarnings("unchecked")
    private static <E> List<E> of(Class<E> type) {
        return (List<E>) typed.stream().filter(type::isInstance).toList();
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String body = path.equals("/log.js")
                    ? "console.log('from file');\n"
                    : "<!doctype html><title>start</title><body style=\"margin:0\"><a id=l href=\"/linked\" style=\"display:block;height:60px\">link</a>"
                    + "<script src=\"/log.js\"></script></body>";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", path.endsWith(".js") ? "text/javascript" : "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).build());
        Navigation nav = browser.navigation();
        try {
            List<io.vlinx.webview.BrowserEvent> all = new CopyOnWriteArrayList<>();
            browser.on(io.vlinx.webview.BrowserEvent.class, all::add);
            browser.on(BrowserEvent.class, typed::add);
            nav.loadUrlAndWait(base + "/page");

            check("ConsoleMessageReceived from a script file: message, source, line", waitFor(() -> of(ConsoleMessageReceived.class).stream()
                    .map(ConsoleMessageReceived::consoleMessage).anyMatch(m -> m.message().equals("from file")
                            && m.source().equals(base + "/log.js") && m.lineNumber() == 1 && m.level() == ConsoleMessageLevel.LOG), 5));
            js("console.debug('d'); console.warn('w'); console.error('e'); 1");
            check("ConsoleMessage.level: debug/warn/error", waitFor(() -> {
                List<ConsoleMessage> msgs = of(ConsoleMessageReceived.class).stream().map(ConsoleMessageReceived::consoleMessage).toList();
                return msgs.stream().anyMatch(m -> m.message().equals("d") && m.level() == ConsoleMessageLevel.DEBUG)
                        && msgs.stream().anyMatch(m -> m.message().equals("w") && m.level() == ConsoleMessageLevel.WARNING)
                        && msgs.stream().anyMatch(m -> m.message().equals("e") && m.level() == ConsoleMessageLevel.LEVEL_ERROR);
            }, 5));

            js("document.title = 'renamed'; 1");
            check("TitleChanged.title", waitFor(() -> of(TitleChanged.class).stream().anyMatch(e -> e.title().equals("renamed")), 5));

            browser.setFocus(true).get(5, TimeUnit.SECONDS);
            browser.sendMouseMove(200, 250, 0).get(5, TimeUnit.SECONDS);
            Thread.sleep(200);
            browser.sendMouseMove(20, 20, 0).get(5, TimeUnit.SECONDS);
            check("StatusChanged.statusText when hovering a link", waitFor(() -> of(StatusChanged.class).stream()
                    .anyMatch(e -> e.statusText().equals(base + "/linked")), 5));
            browser.sendMouseMove(200, 250, 0).get(5, TimeUnit.SECONDS);
            check("StatusChanged.statusText cleared when leaving the link", waitFor(() -> {
                List<StatusChanged> s = of(StatusChanged.class);
                return !s.isEmpty() && s.get(s.size() - 1).statusText().isEmpty();
            }, 5));

            js("const f = document.createElement('iframe'); f.id = 'child'; f.srcdoc = '<p>x'; document.body.appendChild(f); 1");
            check("FrameCreated.frame is the new child frame", waitFor(() -> of(FrameCreated.class).stream()
                    .anyMatch(e -> !e.frame().equals(browser.mainFrame().orElseThrow())), 5));
            js("document.getElementById('child').remove(); 1");
            check("FrameDeleted.frame after removing the iframe", waitFor(() -> of(FrameDeleted.class).stream()
                    .anyMatch(e -> !e.frame().equals(browser.mainFrame().orElseThrow())), 5));

            browser.permissions().set(RequestPermissionCallback.class, (p, tell) -> tell.grant());
            js("navigator.mediaDevices.getUserMedia({video: true}).then(s => { window.stream = s; }); 1");
            check("MediaStreamCaptureStarted.mediaStreamType VIDEO", waitFor(() -> of(MediaStreamCaptureStarted.class).stream()
                    .anyMatch(e -> e.mediaStreamType() == MediaStreamType.VIDEO), 10));
            for (int i = 0; i < 100 && !Boolean.TRUE.equals(js("!!window.stream")); i++) Thread.sleep(50);
            js("window.stream.getTracks().forEach(t => t.stop()); 1");
            check("MediaStreamCaptureStopped.mediaStreamType VIDEO", waitFor(() -> of(MediaStreamCaptureStopped.class).stream()
                    .anyMatch(e -> e.mediaStreamType() == MediaStreamType.VIDEO), 10));

            check("BrowserEvent.browser is the browser", !typed.isEmpty() && typed.stream().allMatch(e -> e.browser() == browser));
            check("catch-all observers do not get the typed events twice", all.stream().noneMatch(e -> e instanceof BrowserEvent));

            // Unresponsive: the page blocks its main thread while input arrives.
            browser.executeJavaScript("setTimeout(() => { const end = Date.now() + 40000; while (Date.now() < end) {} }, 100); 1");
            Thread.sleep(500);
            for (int i = 0; i < 6; i++) {
                browser.sendMouseMove(50 + i, 50, 0);
                browser.sendMousePress(50 + i, 50, io.vlinx.webview.MouseButton.LEFT, 1, 0);
                browser.sendMouseRelease(50 + i, 50, io.vlinx.webview.MouseButton.LEFT, 1, 0);
                Thread.sleep(500);
            }
            boolean unresponsive = waitFor(() -> !of(BrowserBecameUnresponsive.class).isEmpty(), 35);
            System.out.println("OBSERVED unresponsive=" + unresponsive);
            check("BrowserBecameUnresponsive while the page blocks input", unresponsive);
            check("BrowserBecameResponsive after the page frees up", waitFor(() -> !of(BrowserBecameResponsive.class).isEmpty(), 30));
        } finally {
            browser.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
