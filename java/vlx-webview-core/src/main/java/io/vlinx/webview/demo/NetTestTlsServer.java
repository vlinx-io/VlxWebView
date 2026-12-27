package io.vlinx.webview.demo;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Local HTTPS test server using a self-signed certificate to exercise certificate-error and
 * client-certificate selection callbacks.
 *
 * <p>The keystore is generated on demand via the JDK's {@code keytool} under
 * {@code ~/Temp/vlx-webview-net/} and reused if already present, avoiding checked-in private keys
 * and expired test certificates.
 *
 * <p>Binds exclusively to IPv4 {@code 127.0.0.1} on a high non-default port.
 */
public final class NetTestTlsServer implements AutoCloseable {

    private static final char[] PASSWORD = "vlxtest".toCharArray();

    private final HttpsServer server;
    /** Request worker pool; shut down explicitly in {@link #close()} so non-daemon threads do not block JVM exit. */
    private final ExecutorService executor = Executors.newFixedThreadPool(4);
    private final int port;
    private final AtomicInteger requestCount = new AtomicInteger();

    /**
     * @param port           local port to listen on
     * @param needClientAuth {@code true} to require client certificate authentication during TLS handshake
     */
    public NetTestTlsServer(int port, boolean needClientAuth) throws Exception {
        this.port = port;
        Path keystore = ensureKeystore();

        KeyStore store = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(keystore)) {
            store.load(in, PASSWORD);
        }
        KeyManagerFactory keyManagers =
                KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keyManagers.init(store, PASSWORD);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(keyManagers.getKeyManagers(), null, null);

        server = HttpsServer.create(
                new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(context) {
            @Override
            public void configure(HttpsParameters params) {
                SSLParameters defaults = context.getDefaultSSLParameters();
                defaults.setNeedClientAuth(needClientAuth);
                params.setSSLParameters(defaults);
            }
        });
        server.setExecutor(executor);
        server.createContext("/", exchange -> {
            requestCount.incrementAndGet();
            byte[] body = ("<!doctype html><html><head><meta charset=\"utf-8\">"
                    + "<title>tls</title></head><body><p id=\"tls\">HTTPS Page</p>"
                    + "</body></html>").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.getResponseHeaders().add("Cache-Control", "no-store");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
            exchange.close();
        });
        server.start();
    }

    public String base() {
        return "https://127.0.0.1:" + port;
    }

    public int requestCount() {
        return requestCount.get();
    }

    /** Generates (or reuses) a self-signed certificate with both CN and IP SAN set to {@code 127.0.0.1}. */
    private static Path ensureKeystore() throws IOException, InterruptedException {
        Path directory = Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-net");
        Files.createDirectories(directory);
        Path keystore = directory.resolve("tls-test.p12");
        if (Files.exists(keystore)) {
            return keystore;
        }
        String keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        List<String> command = List.of(keytool,
                "-genkeypair", "-alias", "vlx",
                "-keyalg", "RSA", "-keysize", "2048", "-validity", "365",
                "-dname", "CN=127.0.0.1, OU=vlx-webview, O=vlinx, C=CN",
                "-ext", "SAN=IP:127.0.0.1",
                "-keystore", keystore.toString(),
                "-storetype", "PKCS12",
                "-storepass", new String(PASSWORD),
                "-keypass", new String(PASSWORD));
        Process process = new ProcessBuilder(command)
                .redirectErrorStream(true)
                .start();
        String output = new String(process.getInputStream().readAllBytes(),
                StandardCharsets.UTF_8);
        if (process.waitFor() != 0) {
            throw new IOException("keytool failed to generate test certificate: " + output);
        }
        return keystore;
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }
}
