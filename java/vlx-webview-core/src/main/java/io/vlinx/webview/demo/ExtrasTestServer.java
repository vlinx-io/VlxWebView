package io.vlinx.webview.demo;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Local HTTP test server for peripheral browser API acceptance checks ({@link ExtrasAcceptance}).
 * Separated from {@link NetTestServer} because these checks exercise distinct page fixtures
 * (measurable layout boxes, deterministic find-in-page text, file downloads, and printable pages).
 *
 * <p>Binds exclusively to {@code 127.0.0.1} on a high non-default port ({@link #PORT}).
 *
 * <table>
 * <tr><th>Path</th><th>Content</th></tr>
 * <tr><td>{@code /}</td><td>Home page with a 100-CSS-pixel square for zoom verification</td></tr>
 * <tr><td>{@code /other}</td><td>Same layout with a distinct title for per-origin zoom scoping</td></tr>
 * <tr><td>{@code /find}</td><td>Multi-paragraph text containing an exact number of target tokens</td></tr>
 * <tr><td>{@code /fullscreen}</td><td>Button that triggers {@code requestFullscreen()} on click</td></tr>
 * <tr><td>{@code /permission}</td><td>Buttons requesting geolocation, notifications, and camera/microphone</td></tr>
 * <tr><td>{@code /counter}</td><td>Cacheable plain-text counter incrementing on each origin hit</td></tr>
 * <tr><td>{@code /download/<name>?bytes=<count>}</td><td>Attachment response with {@code Content-Disposition}</td></tr>
 * <tr><td>{@code /downloadpage}</td><td>Two download links (small fast file and large throttled file)</td></tr>
 * <tr><td>{@code /print}</td><td>Three-page printable document</td></tr>
 * <tr><td>{@code /media}</td><td>Synthesized Web Audio sine wave</td></tr>
 * <tr><td>{@code /pdf}</td><td>Minimal valid single-page PDF for built-in PDF viewer toggle checks</td></tr>
 * <tr><td>{@code /capture}</td><td>Button invoking {@code getDisplayMedia} for screen capture</td></tr>
 * <tr><td>{@code /menu}</td><td>Plain text and pre-filled input field for context-menu model checks</td></tr>
 * </table>
 */
public final class ExtrasTestServer implements AutoCloseable {

    /** High non-default local port distinct from {@link NetTestServer#PORT} (18742). */
    public static final int PORT = 18746;

    /** Lowercase search token repeated {@link #FIND_COUNT} times on {@code /find}. */
    public static final String FIND_WORD = "vlxneedle";

    /** Exact number of lowercase {@link #FIND_WORD} occurrences on {@code /find}. */
    public static final int FIND_COUNT = 37;

    /** Uppercase variant appearing once on {@code /find} for case-sensitivity checks. */
    public static final String FIND_WORD_UPPER = "VLXNEEDLE";

    private final HttpServer server;
    /** Request worker pool; shut down explicitly in {@link #close()} so non-daemon threads do not block JVM exit. */
    private final ExecutorService executor = Executors.newFixedThreadPool(8);
    private final AtomicInteger counter = new AtomicInteger();
    private final AtomicInteger requestCount = new AtomicInteger();
    private final List<String> paths = new CopyOnWriteArrayList<>();
    private final Map<String, AtomicInteger> perPath = new ConcurrentHashMap<>();

    public ExtrasTestServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"),
                PORT), 0);
        server.setExecutor(executor);
        server.createContext("/", this::route);
        server.start();
    }

    public String base() {
        return "http://127.0.0.1:" + PORT;
    }

    /** Alternate hostname pointing to the same local server, providing a distinct origin for per-origin zoom checks. */
    public String otherOriginBase() {
        return "http://localhost:" + PORT;
    }

    public String url(String path) {
        return base() + path;
    }

    public int requestCount() {
        return requestCount.get();
    }

    public int countOf(String path) {
        AtomicInteger found = perPath.get(path);
        return found == null ? 0 : found.get();
    }

    public List<String> paths() {
        return List.copyOf(paths);
    }

    public void resetCounters() {
        requestCount.set(0);
        paths.clear();
        perPath.clear();
    }

    private void route(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        requestCount.incrementAndGet();
        paths.add(path);
        perPath.computeIfAbsent(path, ignored -> new AtomicInteger()).incrementAndGet();
        try {
            if (path.startsWith("/download/")) {
                download(exchange, path.substring("/download/".length()));
                return;
            }
            switch (path) {
                case "/" -> html(exchange, boxPage("Home"));
                case "/other" -> html(exchange, boxPage("Other Page"));
                case "/find" -> html(exchange, findPage());
                case "/fullscreen" -> html(exchange, fullscreenPage());
                case "/permission" -> html(exchange, permissionPage());
                case "/downloadpage" -> html(exchange, downloadPage());
                case "/print" -> html(exchange, printPage());
                case "/media" -> html(exchange, mediaPage());
                case "/capture" -> html(exchange, capturePage());
                case "/menu" -> html(exchange, menuPage());
                case "/dialog" -> html(exchange, dialogPage());
                case "/unload" -> html(exchange, unloadPage());
                case "/settings" -> html(exchange, settingsPage());
                case "/pixel.png" -> send(exchange, 200, "image/png", onePixelPng());
                case "/gbk" -> send(exchange, 200, "text/html", gbkPage());
                case "/ascii" -> send(exchange, 200, "text/html",
                        ("<!doctype html><html><body><p id=\"text\">abc</p></body></html>")
                                .getBytes(StandardCharsets.US_ASCII));
                case "/blank" -> html(exchange, "<!doctype html><html><body></body></html>");
                case "/echo" -> html(exchange, "<!doctype html><html><body><p id=\"ua\">"
                        + escape(first(exchange, "User-Agent")) + "</p><p id=\"al\">"
                        + escape(first(exchange, "Accept-Language")) + "</p></body></html>");
                case "/events" -> html(exchange, eventsPage());
                case "/favicon" -> html(exchange, """
                        <!doctype html>
                        <html><head><meta charset="utf-8"><title>Page With Favicon</title>
                        <link rel="icon" type="image/png" href="/pixel.png"></head>
                        <body>Has favicon</body></html>
                        """);
                case "/inframe" -> html(exchange, "<!doctype html><html><body>Child frame</body></html>");
                case "/counter" -> cacheable(exchange,
                        String.valueOf(counter.incrementAndGet()));
                case "/pdf" -> send(exchange, 200, "application/pdf", minimalPdf());
                default -> send(exchange, 404, "text/plain; charset=utf-8",
                        "Not found".getBytes(StandardCharsets.UTF_8));
            }
        } finally {
            exchange.close();
        }
    }

    /**
     * Page containing a fixed 100x100 CSS-pixel square for zoom and layout inspection.
     */
    private String boxPage(String title) {
        return """
                <!doctype html>
                <html><head><meta charset="utf-8"><title>%s</title>
                <style>#box { width: 100px; height: 100px; background: #4a7; }</style>
                </head><body>
                <h1>%s</h1>
                <div id="box"></div>
                </body></html>
                """.formatted(title, title);
    }

    /**
     * Long document containing {@link #FIND_COUNT} lowercase occurrences of {@link #FIND_WORD}
     * plus one uppercase {@link #FIND_WORD_UPPER} occurrence for case-sensitive search testing.
     */
    private String findPage() {
        StringBuilder body = new StringBuilder();
        for (int i = 0; i < FIND_COUNT; i++) {
            body.append("<p>Paragraph ").append(i + 1).append(": here is one ")
                    .append(FIND_WORD).append(" keyword along with filler words.</p>\n");
        }
        body.append("<p>Final uppercase paragraph: ").append(FIND_WORD_UPPER).append("</p>\n");
        return "<!doctype html><html><head><meta charset=\"utf-8\"><title>Find</title></head>"
                + "<body>" + body + "</body></html>";
    }

    private String fullscreenPage() {
        return """
                <!doctype html>
                <html><head><meta charset="utf-8"><title>Fullscreen</title></head>
                <body style="margin:0">
                <div id="stage" style="width:200px;height:120px;background:#37a"></div>
                <button id="go" style="display:block;width:200px;height:60px">Enter Fullscreen</button>
                <script>
                  window.__vlxFullscreenError = '';
                  document.getElementById('go').addEventListener('click', () => {
                    document.getElementById('stage').requestFullscreen()
                        .catch(e => { window.__vlxFullscreenError = String(e); });
                  });
                  document.addEventListener('fullscreenchange', () => {
                    window.__vlxFullscreenElement = !!document.fullscreenElement;
                  });
                </script>
                </body></html>
                """;
    }

    /**
     * Three buttons requesting geolocation, notifications, and camera/microphone respectively,
     * recording outcomes onto {@code window} properties.
     *
     * <p>Requests are triggered from button clicks rather than on load because permissions such as
     * notifications require a user gesture to enter the permission prompt flow.
     */
    private String permissionPage() {
        return """
                <!doctype html>
                <html><head><meta charset="utf-8"><title>Permissions</title>
                <style>button { display: block; width: 200px; height: 60px; margin: 0; }</style>
                </head><body style="margin:0">
                <button id="geo">Request Geolocation</button>
                <button id="notify">Request Notifications</button>
                <button id="media">Request Camera</button>
                <script>
                  window.__vlxGeo = '';
                  window.__vlxNotify = '';
                  window.__vlxMedia = '';
                  document.getElementById('geo').addEventListener('click', () => {
                    navigator.geolocation.getCurrentPosition(
                        () => { window.__vlxGeo = 'granted'; },
                        e => { window.__vlxGeo = 'denied:' + e.code; });
                  });
                  document.getElementById('notify').addEventListener('click', () => {
                    Notification.requestPermission().then(r => { window.__vlxNotify = r; });
                  });
                  document.getElementById('media').addEventListener('click', () => {
                    navigator.mediaDevices.getUserMedia({audio: true, video: true})
                        .then(() => { window.__vlxMedia = 'granted'; })
                        .catch(e => { window.__vlxMedia = 'denied:' + e.name; });
                  });
                </script>
                </body></html>
                """;
    }

    /**
     * Two download anchor links; clicked via simulated mouse input so CEF's user-gesture
     * {@code CanDownload} path is exercised.
     */
    private String downloadPage() {
        return """
                <!doctype html>
                <html><head><meta charset="utf-8"><title>Downloads</title>
                <style>a { display: block; width: 300px; height: 60px; background: #ddd; }</style>
                </head><body style="margin:0">
                <a id="small" href="/download/small.bin?bytes=65536">Download Small File</a>
                <a id="big" href="/download/big.bin?bytes=2097152&slice=65536&delay=120">Download Slow File</a>
                </body></html>
                """;
    }

    /** Three-page printable document with explicit page breaks for PDF page-count verification. */
    private String printPage() {
        return """
                <!doctype html>
                <html><head><meta charset="utf-8"><title>Print Test Page</title>
                <style>
                  .page { page-break-after: always; height: 240mm; font-size: 48px; }
                </style></head><body>
                <div class="page">Page 1 VLXPRINT-1</div>
                <div class="page">Page 2 VLXPRINT-2</div>
                <div class="page">Page 3 VLXPRINT-3</div>
                </body></html>
                """;
    }

    /**
     * Synthesizes a 440 Hz sine wave via Web Audio API so real audio playback can be verified
     * without checking binary audio assets into version control.
     */
    private String mediaPage() {
        return """
                <!doctype html>
                <html><head><meta charset="utf-8"><title>Audio Playback</title></head>
                <body style="margin:0">
                <button id="play" style="display:block;width:200px;height:60px">Start Playback</button>
                <script>
                  window.__vlxAudioState = 'idle';
                  document.getElementById('play').addEventListener('click', () => {
                    const context = new AudioContext();
                    const osc = context.createOscillator();
                    const gain = context.createGain();
                    osc.frequency.value = 440;
                    gain.gain.value = 0.2;
                    osc.connect(gain).connect(context.destination);
                    osc.start();
                    window.__vlxAudioState = context.state;
                    context.onstatechange = () => { window.__vlxAudioState = context.state; };
                  });
                </script>
                </body></html>
                """;
    }

    // JavaScript dialog fixture exposing helpers for alert, confirm, and prompt and recording results into DOM nodes.
    private String dialogPage() {
        return """
                <!doctype html>
                <html><head><meta charset="utf-8"><title>Dialogs</title></head>
                <body style="margin:0">
                <p id="alertDone">no</p>
                <p id="confirmResult">none</p>
                <p id="promptResult">none</p>
                <script>
                  window.runAlert = function (text) {
                    alert(text);
                    document.getElementById('alertDone').textContent = 'yes';
                  };
                  window.runConfirm = function (text) {
                    document.getElementById('confirmResult').textContent = String(confirm(text));
                  };
                  window.runPrompt = function (text, preset) {
                    var got = prompt(text, preset);
                    document.getElementById('promptResult').textContent =
                        got === null ? 'null' : got;
                  };
                </script>
                </body></html>
                """;
    }

    // Page registering a beforeunload listener so navigation or reload invokes OnBeforeUnloadDialog.
    private String unloadPage() {
        return """
                <!doctype html>
                <html><head><meta charset="utf-8"><title>Confirm Leave</title></head>
                <body style="margin:0">
                <p id="mark">unload page</p>
                <script>
                  window.addEventListener('beforeunload', function (e) {
                    e.preventDefault();
                    e.returnValue = 'Leave this page?';
                    return 'Leave this page?';
                  });
                </script>
                </body></html>
                """;
    }

    /**
     * Fixture for creation-time {@code BrowserSettings}: mutates {@code document.title} via script
     * and embeds an image.
     *
     * <p>When JavaScript is disabled, the static HTML title remains intact; when images are
     * disabled, the server receives no request for {@code /pixel.png}.
     */
    private String settingsPage() {
        return """
                <!doctype html>
                <html><head><meta charset="utf-8"><title>Script Did Not Run</title></head>
                <body style="margin:0">
                <img src="/pixel.png" width="10" height="10">
                <p id="mark">settings page</p>
                <script>document.title = 'Script Executed';</script>
                </body></html>
                """;
    }

    /**
     * Fixture for page-level events: a top-left anchor (for hover status text), a child iframe
     * (for frame lifecycle events), and three console messages at distinct severity levels.
     */
    private String eventsPage() {
        return """
                <!doctype html>
                <html><head><meta charset="utf-8"><title>Page Events</title></head>
                <body style="margin:0">
                <a href="/other" id="link"
                   style="position:absolute;left:0;top:0;width:200px;height:40px">Link</a>
                <iframe src="/inframe" name="sub" style="position:absolute;top:60px;width:300px;
                        height:100px"></iframe>
                <script>
                  console.log('This is a log message');
                  console.warn('This is a warn message');
                  console.error('This is an error message');
                </script>
                </body></html>
                """;
    }

    /** Minimal 1x1 transparent PNG used to count whether image requests were issued. */
    private byte[] onePixelPng() {
        return java.util.Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk"
                        + "YPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==");
    }

    /**
     * GBK-encoded HTML served <b>without a {@code charset} HTTP header or {@code <meta>} tag</b>.
     *
     * <p>Forces the browser to rely solely on {@code defaultEncoding}: when configured to GBK,
     * the multi-byte payload decodes cleanly to the expected CJK string rather than mojibake.
     */
    private byte[] gbkPage() throws IOException {
        String html = "<!doctype html><html><body><p id=\"text\">\u4e2d\u6587\u6b63\u5e38</p></body></html>";
        return html.getBytes(java.nio.charset.Charset.forName("GBK"));
    }

    /**
     * Context-menu fixture with plain paragraph text at the top and a pre-filled text input below;
     * right-clicking each region yields distinct engine menu models (editable commands vs. read-only).
     */
    private String menuPage() {
        return """
                <!doctype html>
                <html><head><meta charset="utf-8"><title>Context Menu</title></head>
                <body style="margin:0">
                <p id="text" style="height:100px;margin:0">Plain paragraph text; right-click here.</p>
                <input id="field" value="Text inside input field"
                       style="display:block;width:300px;height:60px">
                </body></html>
                """;
    }

    /** Invokes {@code getDisplayMedia} on click and records the outcome onto {@code window.__vlxCapture}. */
    private String capturePage() {
        return """
                <!doctype html>
                <html><head><meta charset="utf-8"><title>Screen Capture</title></head>
                <body style="margin:0">
                <button id="go" style="display:block;width:200px;height:60px">Start Capture</button>
                <script>
                  window.__vlxCapture = '';
                  document.getElementById('go').addEventListener('click', () => {
                    navigator.mediaDevices.getDisplayMedia({video: true})
                        .then(stream => {
                          const track = stream.getVideoTracks()[0];
                          window.__vlxCapture = 'granted:' + (track ? track.label : 'no-track');
                        })
                        .catch(e => { window.__vlxCapture = 'failed:' + e.name + ':' + e.message; });
                  });
                </script>
                </body></html>
                """;
    }

    /**
     * Streams a deterministic attachment whose {@code i}-th byte is {@code 'A' + (i % 26)}.
     *
     * <p>{@code slice} and {@code delay} throttle delivery across chunks so pause, resume, and
     * cancel operations can be exercised reliably against a loopback download.
     */
    private void download(HttpExchange exchange, String name) throws IOException {
        Map<String, String> query = query(exchange);
        int bytes = Integer.parseInt(query.getOrDefault("bytes", "65536"));
        int slice = Integer.parseInt(query.getOrDefault("slice", String.valueOf(bytes)));
        long delay = Long.parseLong(query.getOrDefault("delay", "0"));

        exchange.getResponseHeaders().add("Content-Disposition",
                "attachment; filename=\"" + name + "\"");
        exchange.getResponseHeaders().add("Content-Type", "application/octet-stream");
        exchange.getResponseHeaders().add("Cache-Control", "no-store");
        exchange.sendResponseHeaders(200, bytes);
        try (OutputStream out = exchange.getResponseBody()) {
            byte[] chunk = new byte[Math.min(slice, bytes)];
            int written = 0;
            while (written < bytes) {
                int count = Math.min(chunk.length, bytes - written);
                for (int i = 0; i < count; i++) {
                    chunk[i] = (byte) ('A' + ((written + i) % 26));
                }
                out.write(chunk, 0, count);
                out.flush();
                written += count;
                if (delay > 0 && written < bytes) {
                    try {
                        Thread.sleep(delay);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }
        }
    }

    /** Builds a minimal valid single-page PDF containing the text {@code VLXPDF}. */
    private byte[] minimalPdf() {
        String content = "BT /F1 36 Tf 72 700 Td (VLXPDF) Tj ET";
        StringBuilder pdf = new StringBuilder();
        List<Integer> offsets = new java.util.ArrayList<>();
        pdf.append("%PDF-1.4\n");
        offsets.add(pdf.length());
        pdf.append("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
        offsets.add(pdf.length());
        pdf.append("2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n");
        offsets.add(pdf.length());
        pdf.append("3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792]")
           .append(" /Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R >>\nendobj\n");
        offsets.add(pdf.length());
        pdf.append("4 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>\nendobj\n");
        offsets.add(pdf.length());
        pdf.append("5 0 obj\n<< /Length ").append(content.length()).append(" >>\nstream\n")
           .append(content).append("\nendstream\nendobj\n");
        int xref = pdf.length();
        pdf.append("xref\n0 ").append(offsets.size() + 1).append("\n");
        pdf.append("0000000000 65535 f \n");
        for (int offset : offsets) {
            pdf.append(String.format("%010d 00000 n \n", offset));
        }
        pdf.append("trailer\n<< /Size ").append(offsets.size() + 1)
           .append(" /Root 1 0 R >>\nstartxref\n").append(xref).append("\n%%EOF\n");
        return pdf.toString().getBytes(StandardCharsets.ISO_8859_1);
    }

    /** Sends a cacheable response to verify whether clearing the HTTP cache triggers a fresh origin request. */
    private void cacheable(HttpExchange exchange, String text) throws IOException {
        exchange.getResponseHeaders().add("Cache-Control", "public, max-age=3600");
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    private void html(HttpExchange exchange, String body) throws IOException {
        send(exchange, 200, "text/html; charset=utf-8", body.getBytes(StandardCharsets.UTF_8));
    }

    private void send(HttpExchange exchange, int status, String contentType, byte[] body)
            throws IOException {
        // Disable HTTP caching by default so server request-count assertions remain deterministic (/counter is the sole exception).
        exchange.getResponseHeaders().add("Cache-Control", "no-store");
        exchange.getResponseHeaders().add("Content-Type", contentType);
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    /** Returns the first value of the given request header, or an empty string if absent. */
    private String first(HttpExchange exchange, String header) {
        List<String> values = exchange.getRequestHeaders().get(header);
        return values == null || values.isEmpty() ? "" : values.get(0);
    }

    /** Escapes HTML special characters before interpolating into markup. */
    private String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    private Map<String, String> query(HttpExchange exchange) {
        Map<String, String> result = new HashMap<>();
        String raw = exchange.getRequestURI().getRawQuery();
        if (raw == null) {
            return result;
        }
        for (String pair : raw.split("&")) {
            int equals = pair.indexOf('=');
            if (equals > 0) {
                result.put(pair.substring(0, equals),
                        java.net.URLDecoder.decode(pair.substring(equals + 1),
                                StandardCharsets.UTF_8));
            }
        }
        return result;
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }
}
