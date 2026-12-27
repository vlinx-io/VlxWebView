package io.vlinx.webview.demo;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Minimal local HTTP proxy used to verify {@code 407 Proxy Authentication Required} challenges.
 *
 * <p>Returns a static HTML payload when valid {@code Basic} proxy credentials are supplied (it does
 * not forward upstream traffic because only the proxy-authentication handshake is under test), and
 * responds with {@code 407} plus {@code Proxy-Authenticate} otherwise.
 *
 * <p>Binds exclusively to IPv4 {@code 127.0.0.1} on a high non-default port.
 */
public final class NetTestProxy implements AutoCloseable {

    public static final String USER = "proxyuser";
    public static final String PASSWORD = "proxypass";

    private final ServerSocket socket;
    private final Thread thread;
    private final AtomicInteger challenges = new AtomicInteger();
    private final List<String> authorizations = new CopyOnWriteArrayList<>();
    private volatile boolean running = true;

    public NetTestProxy(int port) throws IOException {
        socket = new ServerSocket(port, 16, InetAddress.getByName("127.0.0.1"));
        thread = new Thread(this::loop, "vlx-test-proxy");
        thread.setDaemon(true);
        thread.start();
    }

    public int port() {
        return socket.getLocalPort();
    }

    /** Returns the total number of {@code 407} challenges issued so far. */
    public int challenges() {
        return challenges.get();
    }

    /** Returns all {@code Proxy-Authorization} header lines received so far. */
    public List<String> authorizations() {
        return List.copyOf(authorizations);
    }

    private void loop() {
        while (running) {
            try (Socket client = socket.accept()) {
                handle(client);
            } catch (IOException e) {
                if (running) {
                    System.err.println("[test-proxy] " + e);
                }
            }
        }
    }

    private void handle(Socket client) throws IOException {
        BufferedReader reader = new BufferedReader(
                new InputStreamReader(client.getInputStream(), StandardCharsets.ISO_8859_1));
        String requestLine = reader.readLine();
        if (requestLine == null) {
            return;
        }
        List<String> headers = new ArrayList<>();
        String line;
        while ((line = reader.readLine()) != null && !line.isEmpty()) {
            headers.add(line);
        }
        String authorization = headers.stream()
                .filter(header -> header.toLowerCase().startsWith("proxy-authorization:"))
                .findFirst().orElse(null);
        if (authorization != null) {
            authorizations.add(authorization);
        }

        String expected = "Basic " + Base64.getEncoder().encodeToString(
                (USER + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8));
        boolean ok = authorization != null
                && authorization.substring(authorization.indexOf(':') + 1).trim().equals(expected);

        OutputStream out = client.getOutputStream();
        if (ok) {
            byte[] body = ("<!doctype html><html><body><p id=\"proxied\">Proxied</p>"
                    + "</body></html>").getBytes(StandardCharsets.UTF_8);
            out.write(("HTTP/1.1 200 OK\r\n"
                    + "Content-Type: text/html; charset=utf-8\r\n"
                    + "Content-Length: " + body.length + "\r\n"
                    + "Connection: close\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
            out.write(body);
        } else {
            challenges.incrementAndGet();
            byte[] body = "Proxy authentication required".getBytes(StandardCharsets.UTF_8);
            out.write(("HTTP/1.1 407 Proxy Authentication Required\r\n"
                    + "Proxy-Authenticate: Basic realm=\"vlxproxy\"\r\n"
                    + "Content-Type: text/plain; charset=utf-8\r\n"
                    + "Content-Length: " + body.length + "\r\n"
                    + "Connection: close\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
            out.write(body);
        }
        out.flush();
    }

    @Override
    public void close() {
        running = false;
        try {
            socket.close();
        } catch (IOException ignored) {
            // Ignore socket close errors during shutdown
        }
    }
}
