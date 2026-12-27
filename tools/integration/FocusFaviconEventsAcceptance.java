package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.browser.event.FaviconChanged;
import io.vlinx.webview.browser.event.FocusGained;
import io.vlinx.webview.browser.event.FocusLost;
import io.vlinx.webview.browser.event.FocusRequested;
import io.vlinx.webview.browser.event.RenderProcessStarted;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import javax.imageio.ImageIO;

/**
 * JxBrowser-shaped browser events, each with browser(): FocusRequested / FocusGained when the browser takes focus,
 * FocusLost when focus is taken away (only once, not again while unfocused); RenderProcessStarted on the first page
 * and again when a cross-site navigation swaps the render process; FaviconChanged with the downloaded icon image
 * (16x16 red, then blue) when the page's icon changes.
 */
public final class FocusFaviconEventsAcceptance {
    private static int checks;
    private static final List<String> focus = new CopyOnWriteArrayList<>();
    private static final List<Object> favicons = new CopyOnWriteArrayList<>();
    private static final List<Object> started = new CopyOnWriteArrayList<>();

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

    private static byte[] png(Color color) throws Exception {
        BufferedImage image = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        var g = image.createGraphics();
        g.setColor(color);
        g.fillRect(0, 0, 16, 16);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    /** The first pixel of the event's bitmap as "B,G,R,A". */
    private static String firstPixel(FaviconChanged event) {
        byte[] p = event.favicon().pixels();
        return (p[0] & 0xFF) + "," + (p[1] & 0xFF) + "," + (p[2] & 0xFF) + "," + (p[3] & 0xFF);
    }

    public static void main(String[] args) throws Exception {
        byte[] red = png(Color.RED);
        byte[] blue = png(Color.BLUE);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            byte[] body;
            String type;
            if (path.endsWith(".png")) {
                body = path.contains("red") ? red : blue;
                type = "image/png";
            } else {
                String icon = path.contains("red") ? "/red.png" : "/blue.png";
                body = ("<!doctype html><link rel=icon href=" + icon + "><input id=a>").getBytes(StandardCharsets.UTF_8);
                type = "text/html; charset=utf-8";
            }
            exchange.getResponseHeaders().add("Content-Type", type);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        int port = server.getAddress().getPort();
        Browser browser = Browser.launch(BrowserOptions.builder().hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).build());
        try {
            browser.on(FocusRequested.class, e -> focus.add(e.browser() == browser ? "requested" : "requested:other"));
            browser.on(FocusGained.class, e -> focus.add(e.browser() == browser ? "gained" : "gained:other"));
            browser.on(FocusLost.class, e -> focus.add(e.browser() == browser ? "lost" : "lost:other"));
            browser.on(FaviconChanged.class, favicons::add);
            browser.on(RenderProcessStarted.class, started::add);

            browser.navigation().loadUrlAndWait("http://127.0.0.1:" + port + "/red");
            check("FaviconChanged with the page's icon: 16x16, red (BGRA 0,0,255,255), browser() is the browser",
                    waitFor(() -> !favicons.isEmpty(), 5000) && favicons.get(0) instanceof FaviconChanged f
                            && f.browser() == browser && f.favicon().width() == 16 && f.favicon().height() == 16
                            && firstPixel(f).equals("0,0,255,255"));
            browser.navigation().loadUrlAndWait("http://127.0.0.1:" + port + "/blue");
            check("another page with another icon: FaviconChanged with the blue icon",
                    waitFor(() -> favicons.size() >= 2, 5000) && firstPixel((FaviconChanged) favicons.get(favicons.size() - 1)).equals("255,0,0,255"));
            check("RenderProcessStarted on the first page, browser() is the browser",
                    !started.isEmpty() && ((RenderProcessStarted) started.get(0)).browser() == browser);

            browser.focus();
            Thread.sleep(300);
            focus.clear();
            browser.unfocus();
            check("unfocus() while focused: FocusLost", waitFor(() -> focus.equals(List.of("lost")), 3000));
            browser.unfocus();
            Thread.sleep(500);
            check("unfocus() again while unfocused: no second FocusLost", focus.equals(List.of("lost")));
            focus.clear();
            browser.focus();
            check("focus(): FocusRequested then FocusGained", waitFor(() -> focus.equals(List.of("requested", "gained")), 3000));
            System.out.println("OBSERVED focus " + focus);

            int before = started.size();
            browser.navigation().loadUrlAndWait("http://localhost:" + port + "/red");
            check("a cross-site navigation (127.0.0.1 -> localhost): another RenderProcessStarted",
                    waitFor(() -> started.size() > before, 5000));
        } finally {
            browser.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
