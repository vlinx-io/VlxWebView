package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.browser.callback.BeforeFormRepostCallback;
import io.vlinx.webview.navigation.Navigation;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

/**
 * Reloading a page that came from a form POST (as JxBrowser 9.5.0): reload() / reloadIgnoringCache() submit the form
 * again without asking; reloadAndCheckForRepost() / reloadIgnoringCacheAndCheckForRepost() ask the
 * BeforeFormRepostCallback with the engine's own dialog texts (title, message, Continue, Cancel), repost() submits
 * again, cancel() / a throwing callback / no callback leave the page alone; a GET page reloads without asking.
 */
public final class FormRepostAcceptance {
    private static int checks;
    private static final AtomicInteger posts = new AtomicInteger();
    private static final AtomicInteger gets = new AtomicInteger();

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

    /** Wait a while and report whether the POST count stayed at the given value. */
    private static boolean staysAt(int count) throws InterruptedException {
        Thread.sleep(1500);
        return posts.get() == count;
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            boolean post = "POST".equals(exchange.getRequestMethod());
            if (post) posts.incrementAndGet(); else if (exchange.getRequestURI().getPath().equals("/form")) gets.incrementAndGet();
            byte[] body = ("<!doctype html><title>" + (post ? "posted" : "form") + "</title>"
                    + "<form id=f method=post action=/done><input name=a value=1></form>").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.getResponseHeaders().add("Cache-Control", "no-store");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        Browser browser = Browser.launch(BrowserOptions.builder().hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(300, 200).build());
        try {
            Navigation navigation = browser.navigation();
            navigation.loadUrlAndWait(base + "/form");
            browser.mainFrame().orElseThrow().executeJavaScriptAsync("document.getElementById('f').submit()");
            check("the form is submitted once (POST)", waitFor(() -> posts.get() == 1, 5000));
            Thread.sleep(500);

            List<BeforeFormRepostCallback.Params> asked = new CopyOnWriteArrayList<>();
            browser.set(BeforeFormRepostCallback.class, (params, action) -> { asked.add(params); action.cancel(); });
            navigation.reload();
            check("reload(): submits again without asking (as 9.5.0)", waitFor(() -> posts.get() == 2, 5000) && asked.isEmpty());
            Thread.sleep(500);
            navigation.reloadIgnoringCache();
            check("reloadIgnoringCache(): submits again without asking", waitFor(() -> posts.get() == 3, 5000) && asked.isEmpty());
            Thread.sleep(500);

            navigation.reloadAndCheckForRepost();
            check("reloadAndCheckForRepost(): the callback is asked", waitFor(() -> asked.size() == 1, 5000));
            BeforeFormRepostCallback.Params params = asked.get(0);
            System.out.println("OBSERVED title='" + params.title() + "' message='" + params.message() + "' repost='"
                    + params.repostActionText() + "' cancel='" + params.cancelActionText() + "'");
            check("the texts are the engine's own dialog texts", params.title().equals("Confirm Form Resubmission")
                    && params.message().startsWith("The page that you're looking for used information that you entered.")
                    && params.repostActionText().equals("Continue") && params.cancelActionText().equals("Cancel"));
            check("cancel(): not submitted again", staysAt(3));

            browser.set(BeforeFormRepostCallback.class, (p, action) -> { asked.add(p); action.repost(); });
            navigation.reloadAndCheckForRepost();
            check("repost(): submitted again", waitFor(() -> posts.get() == 4, 5000) && asked.size() == 2);
            Thread.sleep(500);
            navigation.reloadIgnoringCacheAndCheckForRepost();
            check("reloadIgnoringCacheAndCheckForRepost() + repost(): submitted again", waitFor(() -> posts.get() == 5, 5000) && asked.size() == 3);
            Thread.sleep(500);

            browser.set(BeforeFormRepostCallback.class, (p, action) -> { throw new IllegalStateException("callback failure"); });
            navigation.reloadAndCheckForRepost();
            check("a throwing callback counts as cancel", staysAt(5));
            browser.remove(BeforeFormRepostCallback.class);
            navigation.reloadAndCheckForRepost();
            check("no callback: not submitted again", staysAt(5));

            browser.set(BeforeFormRepostCallback.class, (p, action) -> { asked.add(p); action.cancel(); });
            navigation.loadUrlAndWait(base + "/form");
            int before = gets.get();
            int askedBefore = asked.size();
            navigation.reloadAndCheckForRepost();
            check("a GET page: reloads without asking", waitFor(() -> gets.get() == before + 1, 5000) && asked.size() == askedBefore);
        } finally {
            browser.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
