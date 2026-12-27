package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.ObjectClosedException;
import io.vlinx.webview.frame.EditorCommand;
import io.vlinx.webview.frame.Frame;
import io.vlinx.webview.frame.WebStorage;
import io.vlinx.webview.navigation.Navigation;
import io.vlinx.webview.zoom.Zoom;
import io.vlinx.webview.zoom.ZoomLevel;
import io.vlinx.webview.zoom.ZoomLevels;
import io.vlinx.webview.zoom.ZoomMode;
import io.vlinx.webview.zoom.event.ZoomLevelChanged;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/** Zoom / ZoomLevels, WebStorage and Frame.execute / isCommandEnabled in their synchronous JxBrowser shapes. */
public final class SyncServicesAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean throwsType(Class<? extends Throwable> type, Runnable action) {
        try { action.run(); return false; } catch (RuntimeException e) { return type.isInstance(e); }
    }

    private static boolean waitFor(java.util.function.BooleanSupplier condition) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            if (condition.getAsBoolean()) return true;
            Thread.sleep(50);
        }
        return condition.getAsBoolean();
    }

    private static double dpr(Browser browser) throws Exception {
        return ((Number) browser.executeJavaScript("devicePixelRatio").get(5, TimeUnit.SECONDS)).doubleValue();
    }

    public static void main(String[] args) throws Exception {
        HttpServer a = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        HttpServer b = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        for (HttpServer s : List.of(a, b)) {
            s.createContext("/", exchange -> {
                byte[] bytes = "<!doctype html><body><p id=p contenteditable>select me</p></body>".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });
            s.start();
        }
        String originA = "http://127.0.0.1:" + a.getAddress().getPort();
        String originB = "http://localhost:" + b.getAddress().getPort();
        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).build());
        Navigation nav = browser.navigation();
        Zoom zoom = browser.zoom();
        try {
            nav.loadUrlAndWait(originA + "/a");
            // Zoom.
            check("Zoom.browser", zoom.browser() == browser);
            check("Zoom.level() starts at 100%", zoom.level().equals(ZoomLevel.P_100));
            zoom.level(ZoomLevel.P_150);
            check("Zoom.level(ZoomLevel) applies to the page", zoom.level().equals(ZoomLevel.P_150) && Math.abs(dpr(browser) - 1.5) < 0.01);
            zoom.in();
            check("Zoom.in steps up one level", zoom.level().equals(ZoomLevel.P_175));
            zoom.out();
            zoom.out();
            check("Zoom.out steps down one level each", zoom.level().equals(ZoomLevel.P_125));
            zoom.reset();
            check("Zoom.reset goes back to the default", zoom.level().equals(ZoomLevel.P_100) && Math.abs(dpr(browser) - 1.0) < 0.01);

            zoom.level(ZoomLevel.P_150);
            nav.loadUrlAndWait(originB + "/b");
            check("PER_ORIGIN: another origin uses the default", zoom.level().equals(ZoomLevel.P_100));
            nav.loadUrlAndWait(originA + "/a2");
            check("PER_ORIGIN: the origin keeps its level", zoom.level().equals(ZoomLevel.P_150));
            zoom.mode(ZoomMode.PER_BROWSER);
            check("Zoom.mode(ZoomMode) / mode()", zoom.mode() == ZoomMode.PER_BROWSER);
            zoom.mode(ZoomMode.PER_ORIGIN);
            zoom.reset();
            check("Zoom.isEnabled by default", zoom.isEnabled());
            zoom.disable();
            zoom.in();
            check("Zoom.disable: isEnabled false and zooming has no effect", !zoom.isEnabled() && zoom.level().equals(ZoomLevel.P_100));
            zoom.enable();
            zoom.in();
            check("Zoom.enable: zooming works again", zoom.isEnabled() && zoom.level().equals(ZoomLevel.P_110));
            zoom.reset();

            // ZoomLevels: default level and change events.
            ZoomLevels levels = zoom.zoomLevels();
            List<ZoomLevelChanged> changes = new CopyOnWriteArrayList<>();
            levels.on(ZoomLevelChanged.class, changes::add);
            check("ZoomLevels.defaultLevel() is 100% by default", levels.defaultLevel().equals(ZoomLevel.P_100));
            levels.defaultLevel(ZoomLevel.P_125);
            check("ZoomLevels.defaultLevel(ZoomLevel)", levels.defaultLevel().equals(ZoomLevel.P_125));
            nav.loadUrlAndWait(originB + "/b2");
            check("a page without its own level uses the new default", zoom.level().equals(ZoomLevel.P_125));
            changes.clear();
            zoom.level(ZoomLevel.P_200);
            check("ZoomLevelChanged: level and host", waitFor(() -> changes.stream().anyMatch(e -> e.level().equals(ZoomLevel.P_200)
                    && e.host().value().equals("localhost") && e.zoomLevels() == levels)));
            levels.defaultLevel(ZoomLevel.P_100);
            zoom.reset();

            // WebStorage.
            Frame frame = browser.mainFrame().orElseThrow();
            WebStorage local = frame.localStorage();
            local.clear();
            check("WebStorage.length of an empty store", local.length() == 0);
            local.putItem("k1", "v1");
            local.putItem("k2", "v2");
            check("WebStorage.putItem / item", local.item("k1").orElse("").equals("v1") && local.item("missing").isEmpty());
            check("WebStorage.length after puts", local.length() == 2);
            check("WebStorage.key(index)", List.of("k1", "k2").contains(local.key(0).orElse("")) && throwsType(IllegalArgumentException.class, () -> local.key(5)));
            check("WebStorage.contains", local.contains("k2") && !local.contains("nope"));
            local.removeItem("k1");
            check("WebStorage.removeItem", !local.contains("k1") && local.length() == 1);
            WebStorage session = frame.sessionStorage();
            session.putItem("s", "1");
            check("sessionStorage is separate from localStorage", session.contains("s") && !local.contains("s"));
            local.clear();
            check("WebStorage.clear", local.length() == 0);
            check("page sees the same storage", Boolean.TRUE.equals(browser.executeJavaScript("sessionStorage.getItem('s') === '1'").get(5, TimeUnit.SECONDS)));

            // Frame.execute / isCommandEnabled.
            browser.setFocus(true).get(5, TimeUnit.SECONDS);
            String rect = String.valueOf(browser.executeJavaScript("(r => Math.round(r.left + 5) + ',' + Math.round(r.top + r.height / 2))(document.getElementById('p').getBoundingClientRect())").get(5, TimeUnit.SECONDS));
            int cx = Integer.parseInt(rect.split(",")[0]), cy = Integer.parseInt(rect.split(",")[1]);
            browser.sendMouseMove(cx, cy, 0).get(5, TimeUnit.SECONDS);
            browser.sendMousePress(cx, cy, io.vlinx.webview.MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
            browser.sendMouseRelease(cx, cy, io.vlinx.webview.MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
            Thread.sleep(200);
            check("Frame.execute(selectAll) returns true and selects", frame.execute(EditorCommand.selectAll())
                    && waitFor(() -> {
                        try { return String.valueOf(browser.executeJavaScript("getSelection().toString()").get(5, TimeUnit.SECONDS)).contains("select me"); }
                        catch (Exception e) { return false; }
                    }));
            check("Frame.isCommandEnabled(COPY) with a selection", frame.isCommandEnabled(EditorCommand.Name.COPY));
            browser.executeJavaScript("getSelection().removeAllRanges(); document.activeElement.blur(); 1").get(5, TimeUnit.SECONDS);
            Thread.sleep(200);
            check("Frame.isCommandEnabled(COPY) without a selection is false", !frame.isCommandEnabled(EditorCommand.Name.COPY));
            check("Frame.isCommandEnabled(PASTE) false outside editable, SELECT_ALL true",
                    !frame.isCommandEnabled(EditorCommand.Name.PASTE) && frame.isCommandEnabled(EditorCommand.Name.SELECT_ALL));
            browser.executeJavaScript("document.getElementById('p').focus(); 1").get(5, TimeUnit.SECONDS);
            check("Frame.isCommandEnabled(PASTE) true in an editable element, CUT false without selection",
                    frame.isCommandEnabled(EditorCommand.Name.PASTE) && !frame.isCommandEnabled(EditorCommand.Name.CUT));
            frame.execute(EditorCommand.selectAll());
            check("Frame.isCommandEnabled(CUT) with an editable selection", frame.isCommandEnabled(EditorCommand.Name.CUT));
            frame.execute(EditorCommand.insertText("typed"));
            check("Frame.isCommandEnabled(UNDO) after an edit", waitFor(() -> frame.isCommandEnabled(EditorCommand.Name.UNDO)));
        } finally {
            browser.close();
            a.stop(0);
            b.stop(0);
        }
        check("Zoom after close -> ObjectClosedException", throwsType(ObjectClosedException.class, zoom::level));
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
