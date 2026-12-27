package io.vlinx.webview.demo;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * In-process local HTTP test server for {@link NetAcceptance}.
 *
 * <p><b>Why a dedicated local server is used:</b> Network interception and lifecycle checks must
 * be deterministic and repeatable. External sites change content, time out, or get served from
 * intermediate caches, whereas an in-process server records every exact request path and count.
 *
 * <p>Binds exclusively to IPv4 {@code 127.0.0.1} on a high non-default port ({@link #PORT}).
 *
 * <h2>Endpoints</h2>
 *
 * <table border="1">
 * <tr><td>{@code /}</td><td>Index HTML referencing a stylesheet, script, and image</td></tr>
 * <tr><td>{@code /style.css}, {@code /app.js}</td><td>Subresources referenced by the index page</td></tr>
 * <tr><td>{@code /img/a.png}, {@code /img/b.png}</td><td>Two distinct solid-color PNGs (40x40 red, 80x80 blue)</td></tr>
 * <tr><td>{@code /redirect?to=<path>}</td><td>302 redirect to the target path</td></tr>
 * <tr><td>{@code /auth}</td><td>HTTP Basic authentication endpoint ({@code vlx} / {@code secret})</td></tr>
 * <tr><td>{@code /slow?ms=<millis>}</td><td>Delayed response</td></tr>
 * <tr><td>{@code /big?bytes=<count>}</td><td>Deterministic large response payload</td></tr>
 * <tr><td>{@code /echo}</td><td>Echoes received HTTP method, headers, and request body</td></tr>
 * <tr><td>{@code /text}</td><td>HTML page containing {@link #MARKER} for response rewrite tests</td></tr>
 * <tr><td>{@code /count}</td><td>Total request count received so far</td></tr>
 * </table>
 */
public final class NetTestServer implements AutoCloseable {

    /** High non-default local port (defaults to 18742; override via {@code -Dvlxwebview.netPort=<port>}). */
    public static final int PORT = Integer.getInteger("vlxwebview.netPort", 18742);

    /** Marker token inside {@code /text} targeted by response-body replacement tests. */
    public static final String MARKER = "ORIGINAL-TEXT";

    /** Fixed prefix marker at the start of every 19-byte block in {@code /big}. */
    public static final String BIG_MARKER = "VLXMARKER";

    private final HttpServer server;
    /** Request worker pool; shut down explicitly in {@link #close()} so non-daemon threads do not block JVM exit. */
    private final ExecutorService executor = Executors.newFixedThreadPool(8);
    private final AtomicInteger requestCount = new AtomicInteger();
    private final List<String> paths = new CopyOnWriteArrayList<>();
    private final Map<String, AtomicInteger> perPath = new ConcurrentHashMap<>();
    private final byte[] redPng;
    private final byte[] bluePng;

    public NetTestServer() throws IOException {
        // Bind exclusively to IPv4 127.0.0.1 rather than dual-stack or ::1.
        server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"),
                PORT), 0);
        server.setExecutor(executor);
        redPng = png(Color.RED, 40, 40);
        bluePng = png(Color.BLUE, 80, 80);

        server.createContext("/", this::route);
        server.start();
    }

    public String base() {
        return "http://127.0.0.1:" + PORT;
    }

    public String url(String path) {
        return base() + path;
    }

    /** Returns the total number of HTTP requests received so far. */
    public int requestCount() {
        return requestCount.get();
    }

    /** Returns the number of HTTP requests received for {@code path}. */
    public int countOf(String path) {
        AtomicInteger counter = perPath.get(path);
        return counter == null ? 0 : counter.get();
    }

    /** Returns all requested paths in arrival order. */
    public List<String> paths() {
        return List.copyOf(paths);
    }

    public void resetCounters() {
        requestCount.set(0);
        paths.clear();
        perPath.clear();
    }

    /** Most recent method, headers, and body captured by {@code /echo}. */
    public volatile String lastEchoMethod = "";
    public volatile Map<String, List<String>> lastEchoHeaders = Map.of();
    public volatile String lastEchoBody = "";

    private void route(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        requestCount.incrementAndGet();
        paths.add(path);
        perPath.computeIfAbsent(path, ignored -> new AtomicInteger()).incrementAndGet();
        try {
            switch (path) {
                case "/" -> html(exchange, indexPage());
                case "/style.css" -> send(exchange, 200, "text/css",
                        "body { font-family: sans-serif; }".getBytes(StandardCharsets.UTF_8));
                case "/app.js" -> send(exchange, 200, "application/javascript",
                        "window.vlxLoaded = true;".getBytes(StandardCharsets.UTF_8));
                case "/img/a.png" -> send(exchange, 200, "image/png", redPng);
                case "/img/b.png" -> send(exchange, 200, "image/png", bluePng);
                case "/redirect" -> redirect(exchange);
                case "/auth" -> auth(exchange);
                case "/slow" -> slow(exchange);
                case "/big" -> big(exchange);
                case "/echo" -> echo(exchange);
                case "/text" -> html(exchange, textPage());
                case "/count" -> send(exchange, 200, "text/plain; charset=utf-8",
                        String.valueOf(requestCount.get()).getBytes(StandardCharsets.UTF_8));
                default -> send(exchange, 404, "text/plain; charset=utf-8",
                        "Not found".getBytes(StandardCharsets.UTF_8));
            }
        } finally {
            exchange.close();
        }
    }

    private String indexPage() {
        return """
                <!doctype html>
                <html><head><meta charset="utf-8"><title>vlx network acceptance</title>
                <link rel="stylesheet" href="/style.css"></head>
                <body>
                <h1 id="title">Network Test Page</h1>
                <img id="pic" src="/img/a.png" width="40" height="40">
                <script src="/app.js"></script>
                </body></html>
                """;
    }

    private String textPage() {
        return "<!doctype html><html><head><meta charset=\"utf-8\"><title>text</title></head>"
                + "<body><p id=\"marker\">" + MARKER + "</p></body></html>";
    }

    private void redirect(HttpExchange exchange) throws IOException {
        String to = query(exchange).getOrDefault("to", "/img/b.png");
        exchange.getResponseHeaders().add("Location", to);
        exchange.sendResponseHeaders(302, -1);
    }

    private void auth(HttpExchange exchange) throws IOException {
        String header = exchange.getRequestHeaders().getFirst("Authorization");
        String expected = "Basic " + Base64.getEncoder().encodeToString(
                "vlx:secret".getBytes(StandardCharsets.UTF_8));
        if (expected.equals(header)) {
            send(exchange, 200, "text/plain; charset=utf-8", "Auth OK".getBytes(StandardCharsets.UTF_8));
            return;
        }
        exchange.getResponseHeaders().add("WWW-Authenticate", "Basic realm=\"vlx\"");
        send(exchange, 401, "text/plain; charset=utf-8", "Authentication required".getBytes(StandardCharsets.UTF_8));
    }

    private void slow(HttpExchange exchange) throws IOException {
        long millis = Long.parseLong(query(exchange).getOrDefault("ms", "500"));
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        send(exchange, 200, "text/plain; charset=utf-8",
                ("Waited " + millis + " ms").getBytes(StandardCharsets.UTF_8));
    }

    private void big(HttpExchange exchange) throws IOException {
        int bytes = Integer.parseInt(query(exchange).getOrDefault("bytes", "1048576"));
        send(exchange, 200, "text/plain; charset=utf-8",
                bigBody(bytes).getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Generates a deterministic large payload composed of 19-byte records: 9-byte {@link #BIG_MARKER}
     * + 9-digit monotonically increasing block index + newline.
     *
     * <p>The monotonic counter detects out-of-order chunks immediately, while the 19-byte record
     * width is coprime to CEF's power-of-two (e.g. 64 KB) buffer boundaries so markers inevitably
     * straddle chunk splits and exercise cross-chunk streaming replacement.
     */
    public static String bigBody(int bytes) {
        StringBuilder builder = new StringBuilder(bytes + 32);
        int block = 0;
        while (builder.length() < bytes) {
            builder.append(BIG_MARKER).append(String.format("%09d", block++)).append('\n');
        }
        builder.setLength(bytes);
        return builder.toString();
    }

    private void echo(HttpExchange exchange) throws IOException {
        byte[] body = exchange.getRequestBody().readAllBytes();
        lastEchoMethod = exchange.getRequestMethod();
        lastEchoHeaders = Map.copyOf(exchange.getRequestHeaders());
        lastEchoBody = new String(body, StandardCharsets.UTF_8);

        StringBuilder out = new StringBuilder();
        out.append("method=").append(exchange.getRequestMethod()).append('\n');
        exchange.getRequestHeaders().forEach((name, values) ->
                out.append("header:").append(name).append('=')
                        .append(String.join(",", values)).append('\n'));
        out.append("body=").append(lastEchoBody).append('\n');
        send(exchange, 200, "text/plain; charset=utf-8", out.toString().getBytes(StandardCharsets.UTF_8));
    }

    private void html(HttpExchange exchange, String content) throws IOException {
        send(exchange, 200, "text/html; charset=utf-8",
                content.getBytes(StandardCharsets.UTF_8));
    }

    private void send(HttpExchange exchange, int status, String contentType, byte[] body)
            throws IOException {
        exchange.getResponseHeaders().add("Content-Type", contentType);
        // Prevent caching so repeated page loads always hit the server.
        exchange.getResponseHeaders().add("Cache-Control", "no-store, no-cache, must-revalidate");
        exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        if (body.length > 0) {
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        }
    }

    private static Map<String, String> query(HttpExchange exchange) {
        Map<String, String> result = new HashMap<>();
        String raw = exchange.getRequestURI().getRawQuery();
        if (raw == null || raw.isEmpty()) {
            return result;
        }
        for (String pair : raw.split("&")) {
            int equals = pair.indexOf('=');
            if (equals > 0) {
                result.put(URLDecoder.decode(pair.substring(0, equals), StandardCharsets.UTF_8),
                        URLDecoder.decode(pair.substring(equals + 1), StandardCharsets.UTF_8));
            }
        }
        return result;
    }

    private static byte[] png(Color color, int width, int height) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        graphics.setColor(color);
        graphics.fillRect(0, 0, width, height);
        graphics.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }
}
