package io.vlinx.webview.demo;

import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Local HTTP test page server for {@link EngineAcceptance}.
 *
 * <p>Binds exclusively to {@code 127.0.0.1} on a port above 10000. Autofill and password storage
 * require a real {@code http} origin ({@code data:} URLs and custom schemes do not work), so an
 * actual HTTP server is started here.
 */
public final class EngineTestServer implements AutoCloseable {

    public static final int PORT = 18751;

    private final HttpServer server;
    /** Request handler threads are non-daemon; shut them down on close so the JVM can exit cleanly on failure. */
    private final ExecutorService executor = Executors.newFixedThreadPool(2);

    public EngineTestServer() throws IOException {
        server = HttpServer.create(
                new InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT), 0);
        server.setExecutor(executor);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String body = switch (path) {
                case "/form" -> ADDRESS_FORM;
                case "/login" -> LOGIN_FORM;
                case "/edit" -> EDITABLE;
                default -> "<!doctype html><meta charset=utf-8><title>Engine Patchset Acceptance</title><h1>ok</h1>";
            };
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
    }

    public String url(String path) {
        return base() + path;
    }

    public String base() {
        return "http://127.0.0.1:" + PORT;
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }

    /** Address form with explicit autocomplete attributes so the engine recognizes it as an address form. */
    private static final String ADDRESS_FORM = """
            <!doctype html><meta charset=utf-8><title>Address Form</title>
            <form id="f" method="post" action="/form">
              <input id="name"   name="name"   autocomplete="name">
              <input id="email"  name="email"  autocomplete="email">
              <input id="phone"  name="phone"  autocomplete="tel">
              <input id="street" name="street" autocomplete="street-address">
              <input id="city"   name="city"   autocomplete="address-level2">
              <input id="state"  name="state"  autocomplete="address-level1">
              <input id="zip"    name="zip"    autocomplete="postal-code">
              <input id="cc"     name="cc"     autocomplete="cc-number">
              <button id="submit" type="submit">Submit</button>
            </form>
            """;

    /** Login form. */
    private static final String LOGIN_FORM = """
            <!doctype html><meta charset=utf-8><title>Sign In</title>
            <form id="f" method="post" action="/login">
              <input id="user" name="user" autocomplete="username">
              <input id="pass" name="pass" type="password" autocomplete="current-password">
              <button id="submit" type="submit">Sign In</button>
            </form>
            """;

    /**
     * Contenteditable region pre-populated with an English sentence containing a misspelled word
     * to verify spell checking.
     *
     * <p>Two important details:
     *
     * <p>First, <b>use a full sentence rather than a single word</b>. On macOS, the native system
     * spell checker performs language identification; when the input is reduced to a single short
     * word, language detection fails and zero mistakes are reported (for example, {@code "helo wrld"}
     * flags a misspelling, whereas {@code "helo "} flags none).
     *
     * <p>Second, wrap the misspelled word in a {@code <span>} so the acceptance test can query its
     * exact bounding rectangle for right-clicking instead of estimating coordinates from font size.
     * Wrapping in a {@code <span>} does not affect spell checking, which runs across the full text.
     */
    private static final String EDITABLE = """
            <!doctype html><meta charset=utf-8><title>Editable Region</title>
            <style>#box { width: 600px; height: 120px; border: 1px solid #888;
                          font-size: 24px; padding: 8px; }</style>
            <div id="box" contenteditable="true" spellcheck="true">This <span id="bad">sentense</span> has a mistake in it.</div>
            <div id="mark"></div>
            """;
}
