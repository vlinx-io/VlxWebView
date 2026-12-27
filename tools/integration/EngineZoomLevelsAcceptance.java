package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.Engine;
import io.vlinx.webview.RenderingMode;
import io.vlinx.webview.profile.Profile;
import io.vlinx.webview.zoom.ZoomLevel;
import io.vlinx.webview.zoom.event.ZoomLevelChanged;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

/**
 * Profile.zoomLevels() / Engine.zoomLevels() in an engine: a default level set on the profile with no browser open
 * zooms the pages of every browser of that profile (also ones opened later), not those of other profiles; changing it
 * reaches the open browsers; a zoom change in any browser of the profile is reported on the profile's ZoomLevels.
 * The zoom is read from the page: window.innerWidth of a 1280-wide view is 1280 / zoom.
 */
public final class EngineZoomLevelsAcceptance {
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

    private static int innerWidth(Browser browser) {
        Object value = browser.mainFrame().orElseThrow().executeJavaScript("String(window.innerWidth)");
        return Integer.parseInt(String.valueOf(value));
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] bytes = "<!doctype html><body>zoom".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        String page = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
        Engine engine = Engine.newInstance(RenderingMode.OFF_SCREEN);
        try {
            Profile work = engine.profiles().newProfile("work");
            check("Engine.zoomLevels() is the default profile's; both start at 100%", engine.zoomLevels() == engine.profiles().defaultProfile().zoomLevels()
                    && work.zoomLevels().defaultLevel().equals(ZoomLevel.P_100) && engine.zoomLevels().defaultLevel().equals(ZoomLevel.P_100));
            List<ZoomLevelChanged> changes = new CopyOnWriteArrayList<>();
            work.zoomLevels().on(ZoomLevelChanged.class, changes::add);

            work.zoomLevels().defaultLevel(ZoomLevel.P_200);
            check("set on the profile with no browser open; it reads back", work.browsers().isEmpty()
                    && work.zoomLevels().defaultLevel().equals(ZoomLevel.P_200));
            Browser first = work.newBrowser();
            first.navigation().loadUrlAndWait(page);
            Browser outsider = engine.newBrowser();
            outsider.navigation().loadUrlAndWait(page);
            System.out.println("OBSERVED innerWidth: work browser " + innerWidth(first) + ", default profile browser " + innerWidth(outsider));
            check("a browser opened afterwards on the profile shows pages at 200%; the default profile's at 100%",
                    waitFor(() -> innerWidth(first) == 640, 5000) && innerWidth(outsider) == 1280);

            work.zoomLevels().defaultLevel(ZoomLevel.P_125);
            first.navigation().loadUrlAndWait(page + "?again");
            Browser second = work.newBrowser();
            second.navigation().loadUrlAndWait(page);
            System.out.println("OBSERVED innerWidth at 125%: open browser " + innerWidth(first) + ", new browser " + innerWidth(second));
            check("changing it reaches the open browser and a new one (1280 / 1.25 = 1024)",
                    waitFor(() -> innerWidth(first) == 1024, 5000) && waitFor(() -> innerWidth(second) == 1024, 5000)
                            && innerWidth(outsider) == 1280);

            second.zoom().level(ZoomLevel.P_50);
            check("a zoom change in a browser of the profile is reported on the profile's ZoomLevels",
                    waitFor(() -> changes.stream().anyMatch(c -> c.level().equals(ZoomLevel.P_50)), 5000));
            ZoomLevelChanged change = changes.stream().filter(c -> c.level().equals(ZoomLevel.P_50)).findFirst().orElseThrow();
            System.out.println("OBSERVED change " + change.level() + " host " + change.host());
            check("the event names the page's host and the profile's ZoomLevels", change.host().toString().contains("127.0.0.1")
                    && change.zoomLevels() == work.zoomLevels());
        } finally {
            engine.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
