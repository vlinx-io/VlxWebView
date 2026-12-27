package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.browser.callback.OpenExternalAppCallback;
import io.vlinx.webview.navigation.Navigation;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * OpenExternalAppCallback on real external-protocol navigations. Opening uses a scheme no application handles,
 * so no real program starts; the system opener's complaint in the host log shows the URL was handed to the OS.
 */
public final class ExternalAppCallbackAcceptance {
    private static int checks;
    private static Browser browser;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean waitFor(java.util.function.BooleanSupplier condition) throws InterruptedException {
        for (int i = 0; i < 160; i++) {
            if (condition.getAsBoolean()) return true;
            Thread.sleep(50);
        }
        return condition.getAsBoolean();
    }

    private static String hostLog() {
        try {
            return Files.readString(browser.instanceDirectory().resolve("host.log"));
        } catch (Exception e) {
            return "";
        }
    }

    /** Fresh page (external protocol launches are throttled per page), then navigate to the external url. */
    private static void requestExternal(Navigation nav, String page, String url) throws Exception {
        nav.loadUrlAndWait(page);
        browser.executeJavaScript("location.href = '" + url + "'; 1").get(10, TimeUnit.SECONDS);
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] bytes = "<!doctype html><body>page</body>".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        String origin = "http://127.0.0.1:" + server.getAddress().getPort();
        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).build());
        Navigation nav = browser.navigation();
        try {
            OpenExternalAppCallback first = (p, tell) -> tell.cancel();
            check("set returns null when nothing was registered", browser.set(OpenExternalAppCallback.class, first) == null);
            check("get returns the registered callback", browser.get(OpenExternalAppCallback.class).orElse(null) == first);
            List<OpenExternalAppCallback.Params> seen = new CopyOnWriteArrayList<>();
            List<OpenExternalAppCallback.Action> actions = new CopyOnWriteArrayList<>();
            check("set returns the previous callback", browser.set(OpenExternalAppCallback.class,
                    (p, tell) -> { seen.add(p); actions.add(tell); tell.cancel(); }) == first);

            // mailto: has a default application on macOS; cancel so it is not started.
            requestExternal(nav, origin + "/a", "mailto:someone@example.com");
            check("callback asked for mailto:", waitFor(() -> !seen.isEmpty()));
            OpenExternalAppCallback.Params mail = seen.get(0);
            System.out.println("OBSERVED mailto title=" + mail.title() + " message=" + mail.message()
                    + " open=" + mail.openActionText() + " cancel=" + mail.cancelActionText());
            String app = mail.openActionText().startsWith("Open ") ? mail.openActionText().substring(5) : "";
            check("Params.url", mail.url().equals("mailto:someone@example.com"));
            check("Params.title is \"Open <application>?\" with the system's default application",
                    !app.isEmpty() && !app.equals("mailto") && mail.title().equals("Open " + app + "?"));
            check("Params.message names the initiating origin", mail.message().equals(origin + " wants to open this application."));
            check("Params.openActionText is \"Open <application>\"", mail.openActionText().equals("Open " + app));
            check("Params.cancelActionText is Cancel", mail.cancelActionText().equals("Cancel"));
            boolean secondAnswerRejected;
            try { actions.get(0).open(); secondAnswerRejected = false; } catch (IllegalStateException e) { secondAnswerRejected = true; }
            check("an Action answers only once (isClosed, then IllegalStateException)", actions.get(0).isClosed() && secondAnswerRejected);

            // open(): handed to the system opener (which finds no application for this scheme).
            seen.clear();
            browser.set(OpenExternalAppCallback.class, (p, tell) -> { seen.add(p); tell.open(); });
            requestExternal(nav, origin + "/b", "vlxtest-nohandler:opened");
            check("open() hands the url to the system", waitFor(() -> hostLog().contains("vlxtest-nohandler:opened")));
            check("no application known: the scheme stands in for the application name",
                    seen.get(0).title().equals("Open vlxtest-nohandler?") && seen.get(0).openActionText().equals("Open vlxtest-nohandler"));

            // cancel(): nothing is handed over.
            browser.set(OpenExternalAppCallback.class, (p, tell) -> tell.cancel());
            requestExternal(nav, origin + "/c", "vlxtest-nohandler:cancelled");
            Thread.sleep(1500);
            check("cancel() does not open", !hostLog().contains("vlxtest-nohandler:cancelled"));

            // Throwing -> cancel; answering later from another thread works.
            AtomicReference<Boolean> thrown = new AtomicReference<>(false);
            browser.set(OpenExternalAppCallback.class, (p, tell) -> { thrown.set(true); throw new IllegalStateException("boom"); });
            requestExternal(nav, origin + "/d", "vlxtest-nohandler:thrown");
            check("callback was called", waitFor(thrown::get));
            Thread.sleep(1500);
            check("callback throwing -> cancel", !hostLog().contains("vlxtest-nohandler:thrown"));
            browser.set(OpenExternalAppCallback.class, (p, tell) -> new Thread(() -> {
                try { Thread.sleep(500); } catch (InterruptedException ignored) { }
                tell.open();
            }).start());
            requestExternal(nav, origin + "/e", "vlxtest-nohandler:later");
            check("answering later from another thread works", waitFor(() -> hostLog().contains("vlxtest-nohandler:later")));

            check("remove returns the removed callback", browser.remove(OpenExternalAppCallback.class) != null
                    && browser.get(OpenExternalAppCallback.class).isEmpty() && browser.remove(OpenExternalAppCallback.class) == null);
            requestExternal(nav, origin + "/f", "vlxtest-nohandler:removed");
            Thread.sleep(1500);
            check("without a callback nothing is opened", !hostLog().contains("vlxtest-nohandler:removed"));
        } finally {
            browser.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
