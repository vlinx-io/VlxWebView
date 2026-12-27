package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.demo.NetTestProxy;
import io.vlinx.webview.navigation.Navigation;
import io.vlinx.webview.net.AuthCredentials;
import io.vlinx.webview.net.Host;
import io.vlinx.webview.net.Network;
import io.vlinx.webview.net.ProxyConfig;
import io.vlinx.webview.net.callback.AuthenticateCallback;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Network as Advisable and AuthenticateCallback against a local Basic-auth server and a 407 proxy. */
public final class AuthCallbackAcceptance {
    private static int checks;
    private static Browser browser;
    /** Authorization headers that reached the protected pages. */
    private static final List<String> authorizations = new CopyOnWriteArrayList<>();

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean throwsType(Class<? extends Throwable> type, Runnable action) {
        try { action.run(); return false; } catch (RuntimeException e) { return type.isInstance(e); }
    }

    private static boolean waitFor(java.util.function.BooleanSupplier condition) throws InterruptedException {
        for (int i = 0; i < 160; i++) {
            if (condition.getAsBoolean()) return true;
            Thread.sleep(50);
        }
        return condition.getAsBoolean();
    }

    /** Loads and returns the body text, or "" when the navigation did not commit. */
    private static String load(Navigation nav, String url) throws Exception {
        try {
            nav.loadUrlAndWait(url, java.time.Duration.ofSeconds(20));
        } catch (RuntimeException e) {
            System.out.println("OBSERVED load " + url + " -> " + e);
        }
        return String.valueOf(browser.executeJavaScript("document.body ? document.body.innerText : ''").get(10, TimeUnit.SECONDS));
    }

    private static String basic(String user, String password) {
        return "Basic " + Base64.getEncoder().encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
    }

    public static void main(String[] args) throws Exception {
        check("Host.of blank IAE", throwsType(IllegalArgumentException.class, () -> Host.of(" "))
                && throwsType(IllegalArgumentException.class, () -> Host.of("")));
        check("Host.of(value).value()", Host.of("example.com").value().equals("example.com"));

        // /realm/<name>: Basic auth with that realm, user vlx / secret.
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String realm = path.substring(path.lastIndexOf('/') + 1);
            String given = exchange.getRequestHeaders().getFirst("Authorization");
            byte[] body;
            if (basic("vlx", "secret").equals(given)) {
                authorizations.add(realm + " " + given);
                body = ("protected " + realm).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
                exchange.sendResponseHeaders(200, body.length);
            } else {
                body = "need auth".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("WWW-Authenticate", "Basic realm=\"" + realm + "\"");
                exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
                exchange.sendResponseHeaders(401, body.length);
            }
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        int port = server.getAddress().getPort();
        String base = "http://127.0.0.1:" + port + "/realm/";

        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).build());
        Navigation nav = browser.navigation();
        Network network = browser.network();
        try {
            // Advisable contract.
            AuthenticateCallback first = (p, tell) -> tell.cancel();
            check("set returns null when nothing was registered", network.set(AuthenticateCallback.class, first) == null);
            check("get returns the registered callback", network.get(AuthenticateCallback.class).orElse(null) == first);
            List<AuthenticateCallback.Params> seen = new CopyOnWriteArrayList<>();
            List<AuthenticateCallback.Action> actions = new CopyOnWriteArrayList<>();
            AuthenticateCallback giving = (p, tell) -> { seen.add(p); actions.add(tell); tell.authenticate("vlx", "secret"); };
            check("set returns the previous callback", network.set(AuthenticateCallback.class, giving) == first);

            String text = load(nav, base + "a");
            check("authenticate(user, password) -> protected page", text.contains("protected a")
                    && authorizations.contains("a " + basic("vlx", "secret")));
            AuthenticateCallback.Params p = seen.get(0);
            System.out.println("OBSERVED params url=" + p.url() + " scheme=" + p.scheme() + " hostPort=" + p.hostPort()
                    + " proxy=" + p.isProxy());
            check("Params.url is the request url", p.url().equals(base + "a"));
            check("Params.scheme is basic (lower case, as Chromium reports it)", "basic".equals(p.scheme()));
            check("Params.hostPort is the server", p.hostPort().host().value().equals("127.0.0.1") && p.hostPort().port().value() == port);
            check("Params.isProxy false for a server challenge", !p.isProxy());
            check("Params.browser is the browser", p.browser().orElse(null) == browser);
            boolean secondAnswerRejected;
            try { actions.get(0).cancel(); secondAnswerRejected = false; } catch (IllegalStateException e) { secondAnswerRejected = true; }
            check("an Action answers only once (isClosed, then IllegalStateException)", actions.get(0).isClosed() && secondAnswerRejected);

            int before = seen.size();
            text = load(nav, base + "a");
            check("same domain is not asked again after credentials were given", text.contains("protected a") && seen.size() == before);

            network.set(AuthenticateCallback.class, (q, tell) -> { seen.add(q); tell.cancel(); });
            text = load(nav, base + "b");
            check("cancel -> protected page not shown", !text.contains("protected") && authorizations.stream().noneMatch(a -> a.startsWith("b ")));

            AtomicReference<Boolean> thrown = new AtomicReference<>(false);
            network.set(AuthenticateCallback.class, (q, tell) -> { thrown.set(true); throw new IllegalStateException("boom"); });
            text = load(nav, base + "c");
            check("callback throwing -> cancel", thrown.get() && !text.contains("protected"));

            network.set(AuthenticateCallback.class, (q, tell) -> new Thread(() -> {
                try { Thread.sleep(500); } catch (InterruptedException ignored) { }
                tell.authenticate("vlx", "secret");
            }).start());
            text = load(nav, base + "d");
            check("answering later from another thread works", text.contains("protected d"));

            // Explicit handler wins over the callback.
            AtomicReference<Boolean> callbackCalled = new AtomicReference<>(false);
            network.set(AuthenticateCallback.class, (q, tell) -> { callbackCalled.set(true); tell.authenticate("vlx", "secret"); });
            network.setAuthHandler(challenge -> null).get(5, TimeUnit.SECONDS);
            text = load(nav, base + "e");
            check("explicit handler takes precedence", !text.contains("protected") && !callbackCalled.get());
            network.setAuthHandler(null).get(5, TimeUnit.SECONDS);
            text = load(nav, base + "f");
            check("after removing the handler the callback answers again", text.contains("protected f") && callbackCalled.get());

            // Proxy challenge: asked with isProxy (credentials cannot be applied, see AuthenticateCallback).
            seen.clear();
            network.set(AuthenticateCallback.class, (q, tell) -> { seen.add(q); tell.authenticate(NetTestProxy.USER, NetTestProxy.PASSWORD); });
            try (NetTestProxy proxy = new NetTestProxy(0)) {
                network.setProxy(ProxyConfig.custom("127.0.0.1:" + proxy.port(), "<-loopback>")).get(5, TimeUnit.SECONDS);
                nav.loadUrl("http://example.invalid/proxied");
                check("proxy 407 -> asked with isProxy true", waitFor(() -> seen.stream().anyMatch(AuthenticateCallback.Params::isProxy)));
                network.setProxy(ProxyConfig.direct()).get(5, TimeUnit.SECONDS);
            }

            check("remove returns the removed callback", network.remove(AuthenticateCallback.class) != null
                    && network.get(AuthenticateCallback.class).isEmpty() && network.remove(AuthenticateCallback.class) == null);
            text = load(nav, base + "g");
            check("after remove nothing answers: protected page not shown", !text.contains("protected"));
        } finally {
            browser.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
