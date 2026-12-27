package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.Engine;
import io.vlinx.webview.RenderingMode;
import io.vlinx.webview.permission.PermissionType;
import io.vlinx.webview.permission.callback.RequestPermissionCallback;
import io.vlinx.webview.profile.Profile;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Profile.permissions() / Engine.permissions() in an engine: a RequestPermissionCallback set on the profile with no
 * browser open answers the permission requests of every browser of that profile, also ones opened later, not those of
 * other profiles (the default profile has its own); removing it from the profile takes it off the browsers again.
 * Each check uses a fresh origin (a new local server port), since a granted permission sticks per origin.
 */
public final class EnginePermissionsAcceptance {
    private static int checks;
    private static final List<HttpServer> servers = new ArrayList<>();

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    /** A fresh origin serving a page that can ask for the notification permission. */
    private static String origin() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] bytes = ("<!doctype html><body>page<script>window.notify = '';"
                    + "window.askNotify = () => { Notification.requestPermission().then(r => { window.notify = r; }); return 1; };"
                    + "</script>").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        servers.add(server);
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/page";
    }

    /** Load a fresh origin, ask for notifications, return what the page got. */
    private static String ask(Browser browser) throws Exception {
        browser.navigation().loadUrlAndWait(origin());
        browser.mainFrame().orElseThrow().executeJavaScript("askNotify()");
        for (int i = 0; i < 100; i++) {
            Object value = browser.mainFrame().orElseThrow().executeJavaScript("String(window.notify)");
            String text = String.valueOf(value);
            if (!text.isEmpty()) return text;
            Thread.sleep(50);
        }
        return "";
    }

    public static void main(String[] args) throws Exception {
        Engine engine = Engine.newInstance(RenderingMode.OFF_SCREEN);
        try {
            Profile work = engine.profiles().newProfile("work");
            List<RequestPermissionCallback.Params> seen = new CopyOnWriteArrayList<>();
            RequestPermissionCallback granting = (params, tell) -> { seen.add(params); tell.grant(); };
            check("set on the profile with no browser open; get reads it back; the same object each time",
                    work.permissions().set(RequestPermissionCallback.class, granting) == null && work.browsers().isEmpty()
                            && work.permissions().get(RequestPermissionCallback.class).orElse(null) == granting
                            && work.permissions() == work.permissions());
            check("Engine.permissions() is the default profile's", engine.permissions() == engine.profiles().defaultProfile().permissions());

            Browser first = work.newBrowser();
            String firstResult = ask(first);
            Browser second = work.newBrowser();
            String secondResult = ask(second);
            System.out.println("OBSERVED first '" + firstResult + "', second '" + secondResult + "', callback calls " + seen.size());
            check("the profile's callback answers its browsers: both granted", firstResult.equals("granted") && secondResult.equals("granted")
                    && seen.size() == 2 && seen.stream().allMatch(p -> p.permissionType() == PermissionType.NOTIFICATIONS));

            List<RequestPermissionCallback.Params> defaultSeen = new CopyOnWriteArrayList<>();
            engine.permissions().set(RequestPermissionCallback.class, (params, tell) -> { defaultSeen.add(params); tell.deny(); });
            Browser outsider = engine.newBrowser();
            String outsiderResult = ask(outsider);
            System.out.println("OBSERVED default profile browser '" + outsiderResult + "'");
            check("a browser of the default profile is answered by the default profile's callback, not the work one",
                    outsiderResult.equals("denied") && seen.size() == 2 && defaultSeen.size() == 1);

            work.permissions().set(RequestPermissionCallback.class, (params, tell) -> { seen.add(params); tell.deny(); });
            check("replacing the profile's callback reaches the open browsers", ask(first).equals("denied") && seen.size() == 3);

            work.permissions().remove(RequestPermissionCallback.class);
            String afterRemove = ask(second);
            Browser third = work.newBrowser();
            String thirdResult = ask(third);
            System.out.println("OBSERVED after remove: open browser '" + afterRemove + "', new browser '" + thirdResult + "'");
            // with no callback the engine would show its own prompt, which an off-screen browser cannot: the request stays open
            check("removing it from the profile: neither the open nor a new browser is answered by it any more",
                    afterRemove.isEmpty() && thirdResult.isEmpty() && seen.size() == 3 && defaultSeen.size() == 1
                            && work.permissions().get(RequestPermissionCallback.class).isEmpty());
        } finally {
            engine.close();
            servers.forEach(server -> server.stop(0));
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
