package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.Engine;
import io.vlinx.webview.RenderingMode;
import io.vlinx.webview.net.callback.BeforeUrlRequestCallback;
import io.vlinx.webview.net.event.RequestCompleted;
import io.vlinx.webview.profile.Profile;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

/**
 * Profile.network() / Engine.network() in an engine: a BeforeUrlRequestCallback set on the profile with no browser open
 * handles the requests of every browser of the profile (also ones opened later), not of other profiles; a typed event
 * subscribed on the profile arrives from all its browsers; removing the callback takes it off the open browsers.
 */
public final class EngineNetworkAcceptance {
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

    private static String text(Browser browser, String url) {
        browser.navigation().loadUrlAndWait(url);
        Object value = browser.mainFrame().orElseThrow().executeJavaScript("document.body ? document.body.innerText : ''");
        return String.valueOf(value).trim();
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] bytes = ("<!doctype html><body>" + exchange.getRequestURI().getPath().substring(1)).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
        Engine engine = Engine.newInstance(RenderingMode.OFF_SCREEN);
        try {
            Profile work = engine.profiles().newProfile("work");
            check("Engine.network() is the default profile's; the profile's is the same object each time",
                    engine.network() == engine.profiles().defaultProfile().network() && work.network() == work.network());
            List<String> asked = new CopyOnWriteArrayList<>();
            work.network().set(BeforeUrlRequestCallback.class, params -> {
                String url = params.urlRequest().url();
                asked.add(url);
                return url.endsWith("/old") ? BeforeUrlRequestCallback.Response.redirect(base + "new")
                        : BeforeUrlRequestCallback.Response.proceed();
            });
            List<String> completed = new CopyOnWriteArrayList<>();
            work.network().on(RequestCompleted.class, event -> completed.add(event.urlRequest().url()));
            check("set and subscribed on the profile with no browser open", work.browsers().isEmpty()
                    && work.network().get(BeforeUrlRequestCallback.class).isPresent());

            Browser first = work.newBrowser();
            String firstText = text(first, base + "old");
            Browser second = work.newBrowser();
            String secondText = text(second, base + "other");
            System.out.println("OBSERVED first '" + firstText + "', second '" + secondText + "', asked " + asked + ", completed " + completed);
            check("the profile's callback handles its browsers' requests: the first is redirected, both are asked",
                    firstText.equals("new") && secondText.equals("other") && asked.contains(base + "old") && asked.contains(base + "other"));
            check("RequestCompleted subscribed on the profile arrives from both browsers",
                    waitFor(() -> completed.contains(base + "new") && completed.contains(base + "other"), 5000));

            int askedBefore = asked.size();
            Browser outsider = engine.newBrowser();
            String outsiderText = text(outsider, base + "old");
            String outsiderOwn = text(outsider, base + "outsider");
            Thread.sleep(500);
            check("another profile's browser is not handled by it: no redirect, not asked, no event",
                    outsiderText.equals("old") && outsiderOwn.equals("outsider") && asked.size() == askedBefore
                            && asked.stream().noneMatch(url -> url.endsWith("outsider"))
                            && completed.stream().noneMatch(url -> url.endsWith("outsider")));

            work.network().remove(BeforeUrlRequestCallback.class);
            String afterRemove = text(first, base + "old?again");
            check("removing it from the profile takes it off the open browsers", afterRemove.equals("old")
                    && asked.stream().noneMatch(url -> url.endsWith("again")));
        } finally {
            engine.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
