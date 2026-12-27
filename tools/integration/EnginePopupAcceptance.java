package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.Engine;
import io.vlinx.webview.MouseButton;
import io.vlinx.webview.RenderingMode;
import io.vlinx.webview.browser.callback.CreatePopupCallback;
import io.vlinx.webview.browser.callback.OpenPopupCallback;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/**
 * CreatePopupCallback and OpenPopupCallback in an Engine: a click on a page that calls window.open asks
 * CreatePopupCallback (targetUrl, targetName); create() makes a real popup browser in the same engine process and
 * profile, handed to OpenPopupCallback (popupBrowser, initialBounds, scaleFactor); the page and the popup reach each
 * other through window.open's result and window.opener; suppress() gives the page null and opens nothing.
 */
public final class EnginePopupAcceptance {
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

    private static String js(Browser browser, String script) {
        Object value = browser.mainFrame().orElseThrow().executeJavaScript(script);
        return String.valueOf(value);
    }

    private static void click(Browser browser, int x, int y) throws Exception {
        browser.sendMouseMove(x, y, 0).get(5, TimeUnit.SECONDS);
        browser.sendMousePress(x, y, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
        Thread.sleep(60);
        browser.sendMouseRelease(x, y, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String html = path.startsWith("/popup")
                    ? "<!doctype html><title>popup</title><p>popup page"
                    : "<!doctype html><title>opener</title><body style='margin:0'><button id=b style='width:300px;height:200px'"
                      + " onclick=\"window.w = window.open('/popup?from=click', 'named', 'width=320,height=240');"
                      + " window.result = String(window.w === null)\">open</button>";
            byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        String page = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
        Engine engine = Engine.newInstance(RenderingMode.OFF_SCREEN);
        try {
            check("Response.create() / suppress() are distinct answers", CreatePopupCallback.Response.create().isCreate()
                    && !CreatePopupCallback.Response.suppress().isCreate() && OpenPopupCallback.Response.proceed() != null);

            Browser opener = engine.newBrowser();
            List<CreatePopupCallback.Params> asked = new CopyOnWriteArrayList<>();
            CompletableFuture<OpenPopupCallback.Params> opened = new CompletableFuture<>();
            opener.set(CreatePopupCallback.class, params -> { asked.add(params); return CreatePopupCallback.Response.create(); });
            opener.set(OpenPopupCallback.class, params -> { opened.complete(params); return OpenPopupCallback.Response.proceed(); });
            opener.navigation().loadUrlAndWait(page);
            click(opener, 50, 50);
            OpenPopupCallback.Params params;
            try {
                params = opened.get(10, TimeUnit.SECONDS);
            } catch (java.util.concurrent.TimeoutException e) {
                String log = java.nio.file.Files.readString(engine.directory().resolve("host.log"));
                System.out.println("DIAGNOSTIC opener alive " + opener.isAlive());
                try { System.out.println("DIAGNOSTIC result " + js(opener, "String(window.result) + ' ' + document.title")); } catch (RuntimeException x) { System.out.println("DIAGNOSTIC js " + x); }
                System.out.println("DIAGNOSTIC asked " + asked.size() + ", host log tail:\n"
                        + log.substring(Math.max(0, log.length() - 3000)));
                throw e;
            }
            Browser popup = params.popupBrowser();
            System.out.println("OBSERVED CreatePopupCallback: " + asked.stream().map(p -> p.targetUrl() + " '" + p.targetName() + "'").toList());
            check("CreatePopupCallback is asked once with the target url and name", asked.size() == 1
                    && asked.get(0).targetUrl().equals(page + "popup?from=click") && asked.get(0).targetName().equals("named"));
            check("OpenPopupCallback gets a popup browser in the same engine process and profile", popup != null && popup != opener
                    && popup.engine() == engine && popup.hostProcessId() == opener.hostProcessId()
                    && engine.browsers().contains(popup) && engine.profiles().defaultProfile().browsers().contains(popup));
            System.out.println("OBSERVED initialBounds " + params.initialBounds() + " scaleFactor " + params.scaleFactor());
            check("initialBounds has the size window.open asked for; scaleFactor is the opener's",
                    params.initialBounds().width() == 320 && params.initialBounds().height() == 240
                            && params.scaleFactor() == 1.0);

            check("the popup loads the target page", waitFor(() -> {
                try { return js(popup, "document.title").equals("popup"); } catch (RuntimeException e) { return false; }
            }, 10000));
            String openerSeen = js(popup, "window.opener ? window.opener.document.title : 'no opener'");
            String popupSeen = js(opener, "window.w ? window.w.document.title : 'no window'");
            System.out.println("OBSERVED popup sees opener '" + openerSeen + "', opener sees popup '" + popupSeen + "'");
            check("a real popup: it reaches the page through window.opener, the page reaches it through window.open's result",
                    openerSeen.equals("opener") && popupSeen.equals("popup") && js(opener, "window.result").equals("false"));
            check("the popup paints its own frames at the requested size", waitFor(() -> {
                try { return popup.bitmap().width() == 320; } catch (RuntimeException e) { return false; }
            }, 5000));

            popup.close();
            check("closing the popup: it leaves the engine and the page sees it closed", !engine.browsers().contains(popup)
                    && waitFor(() -> js(opener, "String(window.w.closed)").equals("true"), 5000));

            opener.set(CreatePopupCallback.class, p -> { asked.add(p); return CreatePopupCallback.Response.suppress(); });
            int before = engine.browsers().size();
            opener.navigation().loadUrlAndWait(page);
            click(opener, 50, 50);
            check("suppress(): the page's window.open gets null and no browser is opened",
                    waitFor(() -> js(opener, "String(window.result)").equals("true"), 5000) && asked.size() == 2
                            && engine.browsers().size() == before);

            opener.remove(CreatePopupCallback.class);
            opener.remove(OpenPopupCallback.class);
            opener.navigation().loadUrlAndWait(page);
            click(opener, 50, 50);
            check("with both callbacks removed the old popup policy applies again (navigate in place)",
                    waitFor(() -> js(opener, "document.title").equals("popup"), 5000) && engine.browsers().size() == before);
        } finally {
            engine.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
