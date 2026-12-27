package io.vlinx.webview.integration;

import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;
import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.browser.callback.CertificateErrorCallback;
import io.vlinx.webview.browser.callback.SelectClientCertificateCallback;
import io.vlinx.webview.navigation.Navigation;
import io.vlinx.webview.navigation.NavigationException;
import io.vlinx.webview.net.NetError;
import io.vlinx.webview.net.tls.Certificate;
import io.vlinx.webview.net.tls.ClientCertificate;
import io.vlinx.webview.net.tls.KeyStoreType;
import io.vlinx.webview.net.tls.LoadClientCertificateException;
import io.vlinx.webview.net.tls.SslPrivateKey;
import io.vlinx.webview.net.tls.X509Certificates;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;

/** net.tls value types plus CertificateErrorCallback / SelectClientCertificateCallback against a local HTTPS server with an untrusted chain. */
public final class TlsCallbacksAcceptance {
    private static final String PASSWORD = "vlxtest";
    private static int checks;
    private static Path dir;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean throwsType(Class<? extends Throwable> type, ThrowingRunnable action) {
        try { action.run(); return false; } catch (Throwable e) { return type.isInstance(e); }
    }

    interface ThrowingRunnable { void run() throws Exception; }

    private static void keytool(String... args) throws Exception {
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "keytool").toString());
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (process.waitFor() != 0) throw new IllegalStateException("keytool " + String.join(" ", args) + ": " + output);
    }

    /** root (self-signed CA) -> ca (intermediate) -> server (127.0.0.1), all in PKCS12 files under dir. */
    private static void makeChain() throws Exception {
        String[] common = {"-storetype", "PKCS12", "-storepass", PASSWORD, "-keypass", PASSWORD};
        for (String name : List.of("root", "ca", "server", "client")) Files.deleteIfExists(dir.resolve(name + ".p12"));
        keytool(concat(new String[]{"-genkeypair", "-keystore", "root.p12", "-alias", "root", "-keyalg", "RSA", "-validity", "90",
                "-ext", "bc:c", "-dname", "CN=VLX Test Root"}, common));
        keytool(concat(new String[]{"-genkeypair", "-keystore", "ca.p12", "-alias", "ca", "-keyalg", "RSA", "-validity", "90",
                "-ext", "bc:c", "-dname", "CN=VLX Test Intermediate"}, common));
        keytool(concat(new String[]{"-genkeypair", "-keystore", "server.p12", "-alias", "server", "-keyalg", "RSA", "-validity", "90",
                "-dname", "CN=127.0.0.1"}, common));
        keytool(concat(new String[]{"-genkeypair", "-keystore", "client.p12", "-alias", "client", "-keyalg", "RSA", "-validity", "90",
                "-dname", "CN=VLX Test Client"}, common));
        keytool(concat(new String[]{"-exportcert", "-keystore", "root.p12", "-alias", "root", "-rfc", "-file", "root.pem"}, common));
        keytool(concat(new String[]{"-certreq", "-keystore", "ca.p12", "-alias", "ca", "-file", "ca.csr"}, common));
        keytool(concat(new String[]{"-gencert", "-keystore", "root.p12", "-alias", "root", "-ext", "BC=0", "-validity", "90",
                "-infile", "ca.csr", "-outfile", "ca.pem", "-rfc"}, common));
        Files.writeString(dir.resolve("ca-chain.pem"), Files.readString(dir.resolve("root.pem")) + Files.readString(dir.resolve("ca.pem")));
        keytool(concat(new String[]{"-importcert", "-keystore", "ca.p12", "-alias", "ca", "-file", "ca-chain.pem", "-noprompt"}, common));
        keytool(concat(new String[]{"-certreq", "-keystore", "server.p12", "-alias", "server", "-file", "server.csr"}, common));
        keytool(concat(new String[]{"-gencert", "-keystore", "ca.p12", "-alias", "ca", "-validity", "90",
                "-ext", "SAN=IP:127.0.0.1", "-ext", "EKU=serverAuth", "-infile", "server.csr", "-outfile", "server.pem", "-rfc"}, common));
        Files.writeString(dir.resolve("server-chain.pem"), Files.readString(dir.resolve("ca-chain.pem")) + Files.readString(dir.resolve("server.pem")));
        keytool(concat(new String[]{"-importcert", "-keystore", "server.p12", "-alias", "server", "-file", "server-chain.pem", "-noprompt"}, common));
        keytool(concat(new String[]{"-certreq", "-keystore", "client.p12", "-alias", "client", "-file", "client.csr"}, common));
        keytool(concat(new String[]{"-gencert", "-keystore", "ca.p12", "-alias", "ca", "-validity", "90",
                "-ext", "EKU=clientAuth", "-infile", "client.csr", "-outfile", "client.pem", "-rfc"}, common));
        Files.writeString(dir.resolve("client-chain.pem"), Files.readString(dir.resolve("ca-chain.pem")) + Files.readString(dir.resolve("client.pem")));
        keytool(concat(new String[]{"-importcert", "-keystore", "client.p12", "-alias", "client", "-file", "client-chain.pem", "-noprompt"}, common));
    }

    private static String[] concat(String[] a, String[] b) {
        String[] out = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    private static KeyStore load(String name) throws Exception {
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(dir.resolve(name))) { store.load(in, PASSWORD.toCharArray()); }
        return store;
    }

    private static HttpsServer https(KeyStore store, boolean needClientAuth) throws Exception {
        KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(store, PASSWORD.toCharArray());
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(keys.getKeyManagers(), null, null);
        HttpsServer server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(context) {
            @Override public void configure(HttpsParameters params) {
                SSLParameters p = context.getDefaultSSLParameters();
                if (needClientAuth) p.setWantClientAuth(true);
                params.setSSLParameters(p);
            }
        });
        server.createContext("/", exchange -> {
            byte[] body = "<!doctype html><title>tls</title><p id=t>secure page".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        return server;
    }

    private static NetError loadError(Navigation nav, String url) {
        try {
            nav.loadUrlAndWait(url, Duration.ofSeconds(20));
            return NetError.OK;
        } catch (NavigationException e) {
            return e.netError();
        }
    }

    private static String text(Browser browser) {
        Object value = browser.mainFrame().orElseThrow().executeJavaScript("document.body ? document.body.innerText : ''");
        return String.valueOf(value);
    }

    public static void main(String[] args) throws Exception {
        dir = Path.of(System.getProperty("user.home"), "Temp", "vlxb-tls");
        Files.createDirectories(dir);
        makeChain();
        KeyStore serverStore = load("server.p12");
        java.security.cert.Certificate[] serverChain = serverStore.getCertificateChain("server");
        X509Certificate leaf = (X509Certificate) serverChain[0];
        X509Certificate intermediate = (X509Certificate) serverChain[1];
        X509Certificate root = (X509Certificate) serverChain[2];
        System.out.println("OBSERVED chain " + Arrays.stream(serverChain).map(c -> ((X509Certificate) c).getSubjectX500Principal().getName()).toList());

        // ---- value types
        check("X509Certificates.of reads PEM", X509Certificates.of(Files.newInputStream(dir.resolve("server.pem"))).equals(leaf));
        check("X509Certificates.of reads DER", X509Certificates.of(new ByteArrayInputStream(leaf.getEncoded())).equals(leaf));
        check("X509Certificates.of garbage -> CertificateException", throwsType(java.security.cert.CertificateException.class,
                () -> X509Certificates.of(new ByteArrayInputStream("nope".getBytes()))));
        Certificate plain = Certificate.of(leaf);
        check("Certificate.of(x509): derEncodedValue is the DER, no intermediates", Arrays.equals(plain.derEncodedValue(), leaf.getEncoded())
                && plain.intermediateCertificates().isEmpty());
        byte[] copy = plain.derEncodedValue(); copy[0] ^= 1;
        check("Certificate.derEncodedValue returns a copy", Arrays.equals(plain.derEncodedValue(), leaf.getEncoded()));
        Certificate chained = Certificate.of(leaf, List.of(intermediate));
        check("Certificate.of(x509, intermediates)", chained.intermediateCertificates().size() == 1
                && Arrays.equals(chained.intermediateCertificates().get(0).derEncodedValue(), intermediate.getEncoded())
                && chained.intermediateCertificates().get(0).intermediateCertificates().isEmpty());
        check("Certificate.intermediateCertificates is unmodifiable", throwsType(UnsupportedOperationException.class,
                () -> chained.intermediateCertificates().add(plain)));
        check("Certificate.toX509Certificate round-trips", plain.toX509Certificate().orElseThrow().equals(leaf));
        check("Certificate.of null -> NPE", throwsType(NullPointerException.class, () -> Certificate.of(null))
                && throwsType(NullPointerException.class, () -> Certificate.of(leaf, null)));
        check("Certificate value equality", Certificate.of(leaf).equals(plain) && !plain.equals(chained));

        check("SslPrivateKey.of null -> NPE", throwsType(NullPointerException.class, () -> SslPrivateKey.of(null)));
        check("SslPrivateKey.of empty -> IAE", throwsType(IllegalArgumentException.class, () -> SslPrivateKey.of(new byte[0])));
        byte[] keyBytes = load("client.p12").getKey("client", PASSWORD.toCharArray()).getEncoded();
        SslPrivateKey key = SslPrivateKey.of(keyBytes);
        keyBytes[0] ^= 1;
        check("SslPrivateKey.derEncodedValue is the bytes given, copied", !Arrays.equals(key.derEncodedValue(), keyBytes)
                && key.derEncodedValue()[0] == (byte) (keyBytes[0] ^ 1));
        keyBytes[0] ^= 1;

        KeyStore clientStore = load("client.p12");
        java.security.cert.Certificate[] clientChain = clientStore.getCertificateChain("client");
        X509Certificate clientLeaf = (X509Certificate) clientChain[0];
        ClientCertificate cc = ClientCertificate.of(clientLeaf, key);
        check("ClientCertificate.of(x509, key)", Arrays.equals(cc.derEncodedValue(), clientLeaf.getEncoded())
                && cc.intermediateCertificates().isEmpty() && cc.privateKey().equals(key));
        ClientCertificate cc2 = ClientCertificate.of(clientLeaf, key, List.of((X509Certificate) clientChain[1]));
        check("ClientCertificate.of(x509, key, intermediates)", cc2.intermediateCertificates().size() == 1
                && Arrays.equals(cc2.intermediateCertificates().get(0).derEncodedValue(), clientChain[1].getEncoded()));
        check("ClientCertificate.of null -> NPE", throwsType(NullPointerException.class, () -> ClientCertificate.of(clientLeaf, null))
                && throwsType(NullPointerException.class, () -> ClientCertificate.of(null, key)));
        ClientCertificate fromFile = ClientCertificate.of(dir.resolve("client.p12"), PASSWORD, KeyStoreType.PKCS12);
        System.out.println("OBSERVED file chain length " + clientChain.length + " intermediates " + fromFile.intermediateCertificates().size());
        check("ClientCertificate.of(path): leaf, key, intermediates without the self-signed root",
                Arrays.equals(fromFile.derEncodedValue(), clientLeaf.getEncoded())
                        && Arrays.equals(fromFile.privateKey().derEncodedValue(), keyBytes)
                        && fromFile.intermediateCertificates().size() == 1
                        && Arrays.equals(fromFile.intermediateCertificates().get(0).derEncodedValue(), clientChain[1].getEncoded()));
        check("ClientCertificate.of(path) wrong password -> LoadClientCertificateException", throwsType(LoadClientCertificateException.class,
                () -> ClientCertificate.of(dir.resolve("client.p12"), "wrong", KeyStoreType.PKCS12)));
        check("ClientCertificate.of(path) missing file -> LoadClientCertificateException", throwsType(LoadClientCertificateException.class,
                () -> ClientCertificate.of(dir.resolve("missing.p12"), PASSWORD, KeyStoreType.PKCS12)));
        check("KeyStoreType values as in 9.5.0", List.of(KeyStoreType.values()).equals(List.of(KeyStoreType.JCEKS, KeyStoreType.JKS, KeyStoreType.PKCS12)));
        check("SelectClientCertificateCallback.Action.select(-1) -> IAE", throwsType(IllegalArgumentException.class,
                () -> new SelectClientCertificateCallback.Action(r -> {}).select(-1)));
        check("SelectClientCertificateCallback.Action.select(null) -> NPE", throwsType(NullPointerException.class,
                () -> new SelectClientCertificateCallback.Action(r -> {}).select((ClientCertificate) null)));

        // ---- real HTTPS loads
        HttpsServer tls = https(serverStore, false);
        String secure = "https://127.0.0.1:" + tls.getAddress().getPort() + "/page";
        HttpServer plainServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        plainServer.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String html = path.startsWith("/frame") ? "<!doctype html><p>outer<iframe src='" + secure + "?frame'></iframe>" : "<!doctype html><p>plain page";
            byte[] body = html.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        plainServer.start();
        String start = "http://127.0.0.1:" + plainServer.getAddress().getPort() + "/start";
        Browser browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).build());
        Navigation nav = browser.navigation();
        try {
            nav.loadUrlAndWait(start);
            NetError noCallback = loadError(nav, secure + "?none");
            System.out.println("OBSERVED no callback: " + noCallback + " url=" + browser.url());
            check("no callback: deny, load fails with the certificate error", noCallback == NetError.CERT_AUTHORITY_INVALID);

            List<CertificateErrorCallback.Params> asked = new CopyOnWriteArrayList<>();
            browser.set(CertificateErrorCallback.class, (params, action) -> { asked.add(params); action.deny(); });
            nav.loadUrlAndWait(start);
            NetError denied = loadError(nav, secure + "?deny");
            System.out.println("OBSERVED deny: " + denied + " url=" + browser.url() + " text=" + text(browser).replace('\n', ' '));
            check("deny: load fails with CERT_AUTHORITY_INVALID and the error page is shown",
                    denied == NetError.CERT_AUTHORITY_INVALID && text(browser).contains("ERR_CERT_AUTHORITY_INVALID"));
            CertificateErrorCallback.Params p = asked.isEmpty() ? null : asked.get(0);
            byte[] intermediateDer = intermediate.getEncoded();
            check("Params.error is the typed NetError", p != null && p.error() == NetError.CERT_AUTHORITY_INVALID);
            check("Params.url is the failing URL", p != null && p.url().equals(secure + "?deny"));
            check("Params.isMainFrame for a main frame load", p != null && p.isMainFrame());
            System.out.println("OBSERVED certificate intermediates " + (p == null ? "-" : p.certificate().intermediateCertificates().size()));
            check("Params.certificate is the server's leaf with the intermediates it sent", p != null
                    && Arrays.equals(p.certificate().derEncodedValue(), leaf.getEncoded())
                    && p.certificate().intermediateCertificates().stream().anyMatch(c -> Arrays.equals(c.derEncodedValue(), intermediateDer))
                    && p.certificate().toX509Certificate().orElseThrow().equals(leaf));

            browser.set(CertificateErrorCallback.class, (params, action) -> action.cancel());
            nav.loadUrlAndWait(start);
            NetError cancelled = loadError(nav, secure + "?cancel");
            Thread.sleep(500);
            System.out.println("OBSERVED cancel: " + cancelled + " url=" + browser.url() + " text=" + text(browser).replace('\n', ' '));
            check("cancel: load stops, the previous page stays, no error page",
                    cancelled != NetError.OK && browser.url().equals(start) && text(browser).contains("plain page"));

            browser.set(CertificateErrorCallback.class, (params, action) -> { throw new IllegalStateException("boom"); });
            nav.loadUrlAndWait(start);
            NetError threw = loadError(nav, secure + "?throws");
            check("callback throwing -> deny", threw == NetError.CERT_AUTHORITY_INVALID && text(browser).contains("ERR_CERT_AUTHORITY_INVALID"));

            asked.clear();
            browser.set(CertificateErrorCallback.class, (params, action) -> { asked.add(params); action.deny(); });
            nav.loadUrlAndWait(start.replace("/start", "/frame"));
            Thread.sleep(1500);
            System.out.println("OBSERVED iframe asked=" + asked.stream().map(x -> x.url() + " main=" + x.isMainFrame()).toList());

            browser.network().setCertificateHandler(error -> false).get(5, java.util.concurrent.TimeUnit.SECONDS);
            asked.clear();
            NetError legacy = loadError(nav, secure + "?legacy");
            check("Network.setCertificateHandler takes precedence over the callback", legacy == NetError.CERT_AUTHORITY_INVALID && asked.isEmpty());
            browser.network().setCertificateHandler(null).get(5, java.util.concurrent.TimeUnit.SECONDS);

            browser.remove(CertificateErrorCallback.class);
            check("after remove: default deny", loadError(nav, secure + "?removed") == NetError.CERT_AUTHORITY_INVALID);

            // Client certificate: the server asks for one, this machine has none.
            KeyStore clientServerStore = load("server.p12");
            HttpsServer wants = https(clientServerStore, true);
            String wantsUrl = "https://127.0.0.1:" + wants.getAddress().getPort() + "/client";
            List<SelectClientCertificateCallback.Params> certAsked = new CopyOnWriteArrayList<>();
            browser.set(SelectClientCertificateCallback.class, (params, action) -> { certAsked.add(params); action.cancel(); });

            // allow last: Chromium remembers an allowed certificate for the rest of the session.
            browser.set(CertificateErrorCallback.class, (params, action) -> action.allow());
            NetError allowed = loadError(nav, secure + "?allow");
            check("allow: the page loads", allowed == NetError.OK && text(browser).contains("secure page"));
            NetError clientLoad = loadError(nav, wantsUrl);
            SelectClientCertificateCallback.Params cp = certAsked.isEmpty() ? null : certAsked.get(0);
            System.out.println("OBSERVED client cert load " + clientLoad + " asked=" + certAsked.size()
                    + (cp == null ? "" : " " + cp.title() + " | " + cp.message() + " | " + cp.hostPort() + " | " + cp.selectActionText()
                    + " | " + cp.cancelActionText() + " | proxy=" + cp.isProxy() + " | certs=" + cp.certificates().size()));
            check("SelectClientCertificateCallback asked when the server wants a certificate", cp != null);
            check("Params.title", cp.title().equals("Select a certificate"));
            check("Params.message names host:port", cp.message().equals("Select a certificate to authenticate yourself to 127.0.0.1:" + wants.getAddress().getPort()));
            check("Params.hostPort", cp.hostPort().host().value().equals("127.0.0.1") && cp.hostPort().port().value() == wants.getAddress().getPort());
            check("Params.isProxy false for the site itself", !cp.isProxy());
            // The list is what the system certificate store offers: empty on the macOS and Linux test machines,
            // the user's own client certificates on Windows.
            check("Params.certificates is the system store's list and unmodifiable",
                    throwsType(UnsupportedOperationException.class, () -> cp.certificates().add(null)));
            check("cancel with an optional client certificate: the load continues without one", clientLoad == NetError.OK
                    && text(browser).contains("secure page"));
            wants.stop(0);

            HttpsServer wants2 = https(load("server.p12"), true);
            certAsked.clear();
            browser.set(SelectClientCertificateCallback.class, (params, action) -> { certAsked.add(params); throw new IllegalStateException("boom"); });
            NetError threwClient = loadError(nav, "https://127.0.0.1:" + wants2.getAddress().getPort() + "/client");
            System.out.println("OBSERVED client cert callback throwing: " + threwClient + " asked=" + certAsked.size());
            check("client certificate callback throwing -> no certificate, load continues", certAsked.size() == 1 && threwClient == NetError.OK);
            wants2.stop(0);

            HttpsServer wants3 = https(load("server.p12"), true);
            certAsked.clear();
            browser.remove(SelectClientCertificateCallback.class);
            NetError noClientCallback = loadError(nav, "https://127.0.0.1:" + wants3.getAddress().getPort() + "/client");
            System.out.println("OBSERVED no client cert callback: " + noClientCallback);
            check("after remove: not asked, the load continues", certAsked.isEmpty() && noClientCallback == NetError.OK);
            wants3.stop(0);
        } finally {
            browser.close();
            tls.stop(0);
            plainServer.stop(0);
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
