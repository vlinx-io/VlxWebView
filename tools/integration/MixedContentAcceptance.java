package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.BrowserSettings;
import io.vlinx.webview.EngineOptions;
import io.vlinx.webview.browser.callback.CertificateErrorCallback;
import io.vlinx.webview.net.HttpHeader;
import io.vlinx.webview.net.HttpStatus;
import io.vlinx.webview.net.Scheme;
import io.vlinx.webview.net.UrlRequestJob;
import io.vlinx.webview.net.callback.InterceptUrlRequestCallback;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

/**
 * BrowserSettings isAllowRunningInsecureContent / allowRunningInsecureContent / disallowRunningInsecureContent:
 * an HTTPS page (self-signed, accepted through CertificateErrorCallback) loads a script from http://insecure.test/,
 * served by an http scheme callback so nothing leaves the machine. 127.0.0.1 is not used for the script because
 * Chromium treats loopback as trustworthy, which would not be mixed content. Argument: a scratch directory for the key.
 */
public final class MixedContentAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean throwsType(Class<? extends Throwable> type, Runnable action) {
        try { action.run(); return false; } catch (RuntimeException e) { return type.isInstance(e); }
    }

    private static String ran(Browser browser) {
        Object value = browser.mainFrame().orElseThrow().executeJavaScript("String(window.ran)");
        return String.valueOf(value);
    }

    private static Browser launch(InterceptUrlRequestCallback serve, BrowserSettings settings) throws java.io.IOException {
        BrowserOptions.Builder builder = BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .engine(EngineOptions.builder().addScheme(Scheme.HTTP, serve).build())
                .url("about:blank").size(400, 300);
        if (settings != null) builder.settings(settings);
        Browser browser = Browser.launch(builder.build());
        browser.set(CertificateErrorCallback.class, (params, tell) -> tell.allow());
        return browser;
    }

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        Files.createDirectories(dir);
        Files.deleteIfExists(dir.resolve("server.p12"));
        Process keytool = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(), "-genkeypair",
                "-keystore", "server.p12", "-alias", "server", "-keyalg", "RSA", "-validity", "30", "-storetype", "PKCS12",
                "-storepass", "secret1", "-keypass", "secret1", "-dname", "CN=127.0.0.1", "-ext", "SAN=IP:127.0.0.1")
                .directory(dir.toFile()).redirectErrorStream(true).start();
        String keytoolOutput = new String(keytool.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (keytool.waitFor() != 0) throw new IllegalStateException("keytool: " + keytoolOutput);
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(dir.resolve("server.p12"))) { store.load(in, "secret1".toCharArray()); }
        KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(store, "secret1".toCharArray());
        SSLContext tls = SSLContext.getInstance("TLS");
        tls.init(keys.getKeyManagers(), null, null);
        HttpsServer server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(tls));
        server.createContext("/", exchange -> {
            byte[] body = "<!doctype html><script src='http://insecure.test/s.js'></script><p>page".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        String page = "https://127.0.0.1:" + server.getAddress().getPort() + "/";

        AtomicInteger served = new AtomicInteger();
        InterceptUrlRequestCallback serve = params -> {
            if (!params.urlRequest().url().startsWith("http://insecure.test/")) return InterceptUrlRequestCallback.Response.proceed();
            served.incrementAndGet();
            UrlRequestJob job = params.newUrlRequestJob(UrlRequestJob.Options.newBuilder(HttpStatus.OK)
                    .addHttpHeader(HttpHeader.of("Content-Type", "text/javascript")).build());
            job.write("window.ran = (window.ran || 0) + 1;".getBytes(StandardCharsets.UTF_8));
            job.complete();
            return InterceptUrlRequestCallback.Response.intercept(job);
        };

        check("Builder value: off by default, on when set", !BrowserSettings.builder().build().isAllowRunningInsecureContent()
                && BrowserSettings.builder().allowRunningInsecureContent(true).build().isAllowRunningInsecureContent());

        Browser browser = launch(serve, null);
        try {
            BrowserSettings settings = browser.settings();
            browser.navigation().loadUrlAndWait(page);
            check("default: not allowed, and the http script on the https page is blocked", !settings.isAllowRunningInsecureContent()
                    && ran(browser).equals("undefined") && served.get() == 0);

            settings.allowRunningInsecureContent();
            browser.navigation().loadUrlAndWait(page + "?allowed");
            check("allowRunningInsecureContent: reads back true; after a reload the http script runs",
                    settings.isAllowRunningInsecureContent() && ran(browser).equals("1") && served.get() == 1);

            settings.disallowRunningInsecureContent();
            browser.navigation().loadUrlAndWait(page + "?disallowed");
            check("disallowRunningInsecureContent: reads back false; after a reload it is blocked again",
                    !settings.isAllowRunningInsecureContent() && ran(browser).equals("undefined") && served.get() == 1);
        } finally {
            browser.close();
        }

        Browser launched = launch(serve, BrowserSettings.builder().allowRunningInsecureContent(true).build());
        try {
            launched.navigation().loadUrlAndWait(page);
            check("allowed at launch: runs from the start and reads back true", launched.settings().isAllowRunningInsecureContent()
                    && ran(launched).equals("1"));
            check("allowed at launch: disallowing while running is refused", throwsType(UnsupportedOperationException.class,
                    () -> launched.settings().disallowRunningInsecureContent()));
        } finally {
            launched.close();
            server.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
