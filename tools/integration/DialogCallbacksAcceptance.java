package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.MouseButton;
import io.vlinx.webview.browser.callback.AlertCallback;
import io.vlinx.webview.browser.callback.BeforeUnloadCallback;
import io.vlinx.webview.browser.callback.ConfirmCallback;
import io.vlinx.webview.browser.callback.PromptCallback;
import io.vlinx.webview.navigation.Navigation;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Advisable set/get/remove and the four JavaScript dialog callbacks on a real page. */
public final class DialogCallbacksAcceptance {
    private static int checks;
    private static Browser browser;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static Object js(String code) throws Exception {
        return browser.executeJavaScript(code).get(20, TimeUnit.SECONDS);
    }

    private static boolean waitFor(java.util.function.BooleanSupplier condition) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            if (condition.getAsBoolean()) return true;
            Thread.sleep(50);
        }
        return condition.getAsBoolean();
    }

    /** Gives the page sticky user activation (required for beforeunload dialogs). */
    private static void activate() throws Exception {
        browser.setFocus(true).get(5, TimeUnit.SECONDS);
        browser.sendMouseMove(40, 20, 0).get(5, TimeUnit.SECONDS);
        browser.sendMousePress(40, 20, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
        browser.sendMouseRelease(40, 20, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS);
        Thread.sleep(300);
        System.out.println("OBSERVED user activation " + js("navigator.userActivation && navigator.userActivation.hasBeenActive"));
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String body = path.equals("/unload")
                    ? "<!doctype html><title>u</title><body style=\"margin:0;height:200px\"><p>unload</p><script>"
                    + "window.addEventListener('beforeunload', function (e) { e.preventDefault(); e.returnValue = 'stay?'; });</script></body>"
                    : "<!doctype html><title>" + path + "</title><p>" + path;
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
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
            nav.loadUrlAndWait(base + "/page");

            // Advisable contract.
            AlertCallback first = (p, tell) -> tell.ok();
            check("set returns null when nothing was registered", browser.set(AlertCallback.class, first) == null);
            check("get returns the registered callback", browser.get(AlertCallback.class).orElse(null) == first);
            AtomicReference<AlertCallback.Params> alertParams = new AtomicReference<>();
            AlertCallback second = (p, tell) -> { alertParams.set(p); tell.ok(); };
            check("set returns the previous callback", browser.set(AlertCallback.class, second) == first);
            check("get is empty for an unregistered type", browser.get(PromptCallback.class).isEmpty());

            js("window.after = 0; alert('hello alert'); window.after = 1; 1");
            check("alert: callback answered and the script continued", Double.valueOf(1).equals(js("after")));
            AlertCallback.Params ap = alertParams.get();
            System.out.println("OBSERVED alert title=" + ap.title() + " ok=" + ap.okActionText() + " url=" + ap.url());
            check("AlertCallback.Params", "hello alert".equals(ap.message()) && ap.url().startsWith(base)
                    && ap.title().equals("127.0.0.1:" + server.getAddress().getPort() + " says") && "OK".equals(ap.okActionText()));

            // Only AlertCallback is registered: confirm falls through to the default (no handler -> false).
            check("dialog types without a callback keep their default", Boolean.FALSE.equals(js("confirm('no callback')")));

            AtomicReference<ConfirmCallback.Params> confirmParams = new AtomicReference<>();
            browser.set(ConfirmCallback.class, (p, tell) -> { confirmParams.set(p); tell.ok(); });
            check("confirm ok -> true", Boolean.TRUE.equals(js("confirm('sure?')")));
            ConfirmCallback.Params cp = confirmParams.get();
            check("ConfirmCallback.Params", "sure?".equals(cp.message()) && "OK".equals(cp.okActionText())
                    && "Cancel".equals(cp.cancelActionText()) && cp.url().startsWith(base) && cp.title().endsWith(" says"));
            browser.set(ConfirmCallback.class, (p, tell) -> tell.cancel());
            check("confirm cancel -> false", Boolean.FALSE.equals(js("confirm('sure?')")));
            browser.set(ConfirmCallback.class, (p, tell) -> new Thread(() -> {
                try { Thread.sleep(300); } catch (InterruptedException ignored) { }
                tell.ok();
            }).start());
            check("answering later from another thread works", Boolean.TRUE.equals(js("confirm('later')")));
            browser.set(ConfirmCallback.class, (p, tell) -> { throw new IllegalStateException("boom"); });
            check("ConfirmCallback throwing -> cancel", Boolean.FALSE.equals(js("confirm('throws')")));

            AtomicReference<ConfirmCallback.Action> held = new AtomicReference<>();
            browser.set(ConfirmCallback.class, (p, tell) -> { tell.ok(); held.set(tell); });
            js("confirm('twice')");
            boolean secondAnswerRejected;
            try { held.get().cancel(); secondAnswerRejected = false; } catch (IllegalStateException e) { secondAnswerRejected = true; }
            check("an Action answers only once (isClosed, then IllegalStateException)", held.get().isClosed() && secondAnswerRejected);

            AtomicReference<PromptCallback.Params> promptParams = new AtomicReference<>();
            browser.set(PromptCallback.class, (p, tell) -> { promptParams.set(p); tell.ok("typed"); });
            check("prompt ok(text) -> text", "typed".equals(js("prompt('name?', 'default')")));
            PromptCallback.Params pp = promptParams.get();
            check("PromptCallback.Params", "name?".equals(pp.message()) && "default".equals(pp.text())
                    && "OK".equals(pp.okActionText()) && "Cancel".equals(pp.cancelActionText()) && pp.url().startsWith(base));
            System.out.println("OBSERVED prompt title=" + pp.title());
            check("PromptCallback.Params.title: the engine's dialog title for the page origin, as alert",
                    pp.title().equals("127.0.0.1:" + server.getAddress().getPort() + " says"));
            browser.set(PromptCallback.class, (p, tell) -> tell.cancel());
            check("prompt cancel -> null", js("prompt('name?')") == null);
            browser.set(PromptCallback.class, (p, tell) -> { throw new RuntimeException("boom"); });
            check("PromptCallback throwing -> cancel", js("prompt('throws')") == null);
            browser.set(AlertCallback.class, (p, tell) -> { throw new RuntimeException("boom"); });
            js("window.after = 0; alert('throws'); window.after = 2; 1");
            check("AlertCallback throwing -> ok", Double.valueOf(2).equals(js("after")));

            check("remove returns the removed callback", browser.remove(PromptCallback.class) != null
                    && browser.get(PromptCallback.class).isEmpty() && browser.remove(PromptCallback.class) == null);
            check("after remove the default applies again", js("prompt('removed')") == null);

            // BeforeUnload.
            AtomicReference<BeforeUnloadCallback.Params> unload = new AtomicReference<>();
            browser.set(BeforeUnloadCallback.class, (p, tell) -> { unload.set(p); tell.stay(); });
            nav.loadUrlAndWait(base + "/unload");
            activate();
            nav.loadUrl(base + "/away");
            check("beforeunload callback asked on navigation", waitFor(() -> unload.get() != null));
            Thread.sleep(500);
            check("stay keeps the page", browser.url().endsWith("/unload"));
            BeforeUnloadCallback.Params up = unload.get();
            System.out.println("OBSERVED unload title=" + up.title() + " message=" + up.message() + " leave=" + up.leaveActionText());
            check("BeforeUnloadCallback.Params for navigation", !up.isReload() && "Leave site?".equals(up.title())
                    && "Leave".equals(up.leaveActionText()) && "Cancel".equals(up.stayActionText()) && !up.message().isEmpty());
            unload.set(null);
            nav.reload();
            check("beforeunload asked on reload", waitFor(() -> unload.get() != null) && unload.get().isReload()
                    && "Reload site?".equals(unload.get().title()) && "Reload".equals(unload.get().leaveActionText()));
            Thread.sleep(300);
            browser.set(BeforeUnloadCallback.class, (p, tell) -> tell.leave());
            nav.loadUrl(base + "/left");
            check("leave lets the navigation proceed", waitFor(() -> browser.url().endsWith("/left")));
            nav.loadUrlAndWait(base + "/unload");
            for (int i = 0; i < 5 && !Boolean.TRUE.equals(js("navigator.userActivation.hasBeenActive")); i++) activate();
            java.util.concurrent.atomic.AtomicBoolean thrownCalled = new java.util.concurrent.atomic.AtomicBoolean();
            browser.set(BeforeUnloadCallback.class, (p, tell) -> { thrownCalled.set(true); throw new RuntimeException("boom"); });
            nav.loadUrl(base + "/thrown");
            check("BeforeUnloadCallback throwing -> leave", waitFor(() -> browser.url().endsWith("/thrown")) && thrownCalled.get());
        } finally {
            browser.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
