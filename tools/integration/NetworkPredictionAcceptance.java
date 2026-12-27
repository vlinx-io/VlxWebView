package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.profile.Profile;
import io.vlinx.webview.profile.ProfilePreferences;
import io.vlinx.webview.profile.Profiles;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * ProfilePreferences network prediction: with it on, a page's speculation rules prefetch the listed page ahead of
 * time (the server sees the request with Sec-Purpose: prefetch); with it off, nothing is fetched until the user
 * goes there. The switch is read back from the profile preference.
 */
public final class NetworkPredictionAcceptance {
    private static int checks;
    private static final List<String> requests = new CopyOnWriteArrayList<>();

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    /** Load a page whose speculation rules list /next-<tag>; return whether /next-<tag> was prefetched within 4 s. */
    private static boolean prefetched(Browser browser, String base, String tag) throws Exception {
        browser.navigation().loadUrlAndWait(base + "/page-" + tag);
        long deadline = System.currentTimeMillis() + 4000;
        while (System.currentTimeMillis() < deadline) {
            if (requests.stream().anyMatch(r -> r.startsWith("/next-" + tag + " "))) break;
            Thread.sleep(100);
        }
        System.out.println("OBSERVED " + tag + ": " + requests.stream().filter(r -> r.startsWith("/next-" + tag)).toList());
        return requests.stream().anyMatch(r -> r.equals("/next-" + tag + " prefetch"));
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String purpose = exchange.getRequestHeaders().getFirst("Sec-Purpose");
            requests.add(path + " " + (purpose == null ? "-" : purpose));
            String body = path.startsWith("/page-")
                    ? "<!doctype html><p>page<script type=speculationrules>{\"prefetch\":[{\"source\":\"list\",\"urls\":[\"/next-"
                            + path.substring(6) + "\"]}]}</script>"
                    : "<!doctype html><p>next";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.getResponseHeaders().add("Cache-Control", "no-store");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        Path root = Path.of(System.getProperty("user.home"), "Temp", "vlxb-netpredict", "profiles");
        Files.createDirectories(root);
        Profile profile = Profiles.at(root).defaultProfile();
        Browser browser = Browser.launch(BrowserOptions.builder().hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).profile(profile).build());
        try {
            ProfilePreferences prefs = profile.preferences();
            prefs.enableNetworkPrediction();
            check("enableNetworkPrediction: isNetworkPredictionEnabled true", prefs.isNetworkPredictionEnabled());
            check("on: the page's speculation rules prefetch the next page (Sec-Purpose: prefetch)", prefetched(browser, base, "a"));

            prefs.disableNetworkPrediction();
            check("disableNetworkPrediction: isNetworkPredictionEnabled false", !prefs.isNetworkPredictionEnabled());
            check("off: nothing is prefetched", !prefetched(browser, base, "b")
                    && requests.stream().noneMatch(r -> r.startsWith("/next-b")));

            prefs.enableNetworkPrediction();
            check("on again: prefetched again", prefs.isNetworkPredictionEnabled() && prefetched(browser, base, "c"));
        } finally {
            browser.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
