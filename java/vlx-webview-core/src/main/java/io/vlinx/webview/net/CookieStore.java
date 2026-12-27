package io.vlinx.webview.net;

import io.vlinx.webview.protocol.BodyWriter;
import io.vlinx.webview.protocol.Message;
import io.vlinx.webview.protocol.MessageType;

import io.vlinx.webview.time.TimeRange;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Reads, writes, and deletes HTTP cookies.
 *
 * <p>Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.net.CookieStore}.
 *
 * <p>Cookies are stored in the instance's own cache directory (under
 * {@code BrowserOptions.runtimeDirectory}), keeping cookies isolated across separate browser
 * instances. Persistent cookies (with an expiration time) are written to disk, whereas session
 * cookies live only in memory.
 *
 * <p>Disk persistence is flushed periodically by the browser; call {@link #flush()} (or
 * {@link #persist()}) to force an immediate write.
 *
 * <p>Provides two API styles: asynchronous {@link CompletableFuture}-returning methods, and
 * synchronous methods matching JxBrowser's signatures ({@link #cookies()}, {@link #set(Cookie)},
 * {@link #delete(Cookie)}, {@link #deleteAll()}, {@link #persist()}). Synchronous methods block
 * until the host replies and must not be called on a browser event/callback thread.
 */
public final class CookieStore implements io.vlinx.webview.profile.ProfileService {

    /** Owning profile; see {@link io.vlinx.webview.profile.ProfileService}. */
    private volatile io.vlinx.webview.profile.Profile owningProfile;

    @Override
    public io.vlinx.webview.profile.Profile profile() {
        return owningProfile;
    }

    /** Associates this store with its owning profile. <b>For internal use only.</b> */
    public void profile(io.vlinx.webview.profile.Profile profile) {
        this.owningProfile = profile;
    }


    private final NetTransport transport;

    CookieStore(NetTransport transport) {
        this.transport = transport;
    }

    /** Lists all cookies across all domains. */
    public CompletableFuture<List<Cookie>> all() {
        return list("", true);
    }

    /**
     * Lists cookies that would be sent with a request to the given URL.
     *
     * @param url the full URL (e.g., {@code http://127.0.0.1:18742/}); scheme and port participate in matching
     */
    public CompletableFuture<List<Cookie>> forUrl(String url) {
        return list(url, true);
    }

    /** Same as {@link #forUrl(String)}, optionally excluding {@code HttpOnly} cookies inaccessible to page scripts. */
    public CompletableFuture<List<Cookie>> forUrl(String url, boolean includeHttpOnly) {
        return list(url, includeHttpOnly);
    }

    private CompletableFuture<List<Cookie>> list(String url, boolean includeHttpOnly) {
        byte[] body = new BodyWriter().string(url).u8(includeHttpOnly ? 1 : 0).toBytes();
        return transport.send(MessageType.COOKIE_LIST, body).thenApply(response -> {
            requireOk(response);
            var reader = response.reader();
            int count = reader.i32();
            List<Cookie> cookies = new ArrayList<>(Math.max(0, count));
            for (int i = 0; i < count; i++) {
                String name = reader.string();
                String value = reader.string();
                String domain = reader.string();
                String path = reader.string();
                boolean secure = reader.u8() != 0;
                boolean httpOnly = reader.u8() != 0;
                Instant creation = millis(reader.i64());
                Instant lastAccess = millis(reader.i64());
                boolean hasExpires = reader.u8() != 0;
                long expiresMillis = reader.i64();
                Cookie.SameSite sameSite = Cookie.SameSite.fromCode(reader.i32());
                Cookie.Priority priority = Cookie.Priority.fromCode(reader.i32());
                cookies.add(new Cookie(name, value, domain, path, secure, httpOnly,
                        creation, lastAccess, hasExpires ? millis(expiresMillis) : null,
                        sameSite, priority));
            }
            return List.copyOf(cookies);
        });
    }

    /**
     * Sets a cookie.
     *
     * <p>Completes with {@code false} if rejected by the browser. Common rejection causes include
     * a mismatch between {@code url} and {@code domain}, disallowed characters in the value (such
     * as semicolons), or {@code SameSite=None} without {@code secure} enabled.
     *
     * @param url    the origin URL associated with receiving this cookie, used to derive default domain and path
     * @param cookie the cookie to store; {@code creation} and {@code lastAccess} are ignored and populated by the browser
     */
    public CompletableFuture<Boolean> set(String url, Cookie cookie) {
        BodyWriter writer = new BodyWriter()
                .string(url)
                .string(cookie.name())
                .string(cookie.value())
                .string(cookie.domain() == null ? "" : cookie.domain())
                .string(cookie.path() == null ? "" : cookie.path())
                .u8(cookie.secure() ? 1 : 0)
                .u8(cookie.httpOnly() ? 1 : 0)
                .u8(cookie.expires() == null ? 0 : 1)
                .i64(cookie.expires() == null ? 0 : cookie.expires().toEpochMilli())
                .i32(cookie.sameSite().code())
                .i32(cookie.priority().code());
        return transport.send(MessageType.COOKIE_SET, writer.toBytes()).thenApply(response -> {
            requireOk(response);
            return response.reader().i32() > 0;
        });
    }

    /**
     * Deletes matching cookies and returns the number of deleted entries.
     *
     * @param url  restricts deletion to a URL, or empty to match all URLs
     * @param name restricts deletion to a cookie name, or empty to delete all cookies matching {@code url}
     */
    public CompletableFuture<Integer> delete(String url, String name) {
        byte[] body = new BodyWriter().string(url).string(name).toBytes();
        return transport.send(MessageType.COOKIE_DELETE, body).thenApply(response -> {
            requireOk(response);
            return response.reader().i32();
        });
    }

    /** Deletes all cookies asynchronously and returns the number of deleted entries; see {@link #deleteAll()} for the synchronous variant. */
    public CompletableFuture<Integer> deleteAllAsync() {
        return delete("", "");
    }

    // ---- Synchronous methods matching JxBrowser's CookieStore API ----

    /** Matches JxBrowser's ordering: longer paths first, breaking ties by earlier creation time. */
    private static final Comparator<Cookie> ORDER = Comparator
            .comparingInt((Cookie cookie) -> cookie.path() == null ? 0 : cookie.path().length()).reversed()
            .thenComparing(cookie -> cookie.creationTime().toMicros());

    /** Returns an unmodifiable list of all session and persistent cookies, ordered by path length descending then creation time ascending. */
    public List<Cookie> cookies() {
        return sorted(await(all()));
    }

    /**
     * Returns all cookies (including {@code HttpOnly}) matching the given URL, ordered identically to {@link #cookies()}.
     *
     * @throws IllegalArgumentException if {@code url} is empty or blank
     */
    public List<Cookie> cookies(String url) {
        Objects.requireNonNull(url, "url");
        if (url.isBlank()) throw new IllegalArgumentException("url must not be empty or blank");
        return sorted(await(forUrl(url, true)));
    }

    /**
     * Stores a cookie, deriving its request URL from the cookie attributes ({@code https} when
     * {@code secure}, leading dot stripped from domain, path defaulting to {@code /}). Cookies
     * prefixed with {@code __Host-} are stored as host-only without a {@code Domain} attribute.
     * The engine may normalize attributes such as domain or expiration.
     *
     * @throws IllegalArgumentException if the engine rejects the cookie
     */
    public void set(Cookie cookie) {
        Objects.requireNonNull(cookie, "cookie");
        String domain = cookie.domain() == null ? "" : cookie.domain();
        String host = domain.startsWith(".") ? domain.substring(1) : domain;
        if (host.isBlank()) throw new IllegalArgumentException("Cookie has no domain; cannot derive URL");
        String path = cookie.path() == null || cookie.path().isEmpty() ? "/" : cookie.path();
        String url = (cookie.isSecure() ? "https://" : "http://") + host + path;
        Cookie toSet = cookie.name().startsWith("__Host-")
                ? new Cookie(cookie.name(), cookie.value(), "", path, cookie.secure(), cookie.httpOnly(),
                        cookie.creation(), cookie.lastAccess(), cookie.expires(), cookie.sameSite(), cookie.priority())
                : cookie;
        if (!await(set(url, toSet))) {
            throw new IllegalArgumentException("Engine rejected cookie: " + cookie.name() + " @ " + domain + path);
        }
    }

    /** Deletes the cookie matching name, path, and domain (ignoring any leading dot). Call {@link #persist()} to flush changes to disk. */
    public void delete(Cookie cookie) {
        Objects.requireNonNull(cookie, "cookie");
        String path = cookie.path() == null || cookie.path().isEmpty() ? "/" : cookie.path();
        byte[] body = new BodyWriter().string("").string(cookie.name()).u8(1)
                .string(cookie.domain() == null ? "" : cookie.domain()).string(path).toBytes();
        await(count(body));
    }

    /** Deletes all cookies synchronously and returns the number of deleted entries. */
    public int deleteAll() {
        return await(deleteAllAsync());
    }

    /** Deletes all cookies whose creation time falls within {@code [start, end)} and returns the number of deleted entries. */
    public int deleteAll(TimeRange range) {
        Objects.requireNonNull(range, "range");
        byte[] body = new BodyWriter().string("").string("").u8(2)
                .i64(range.start().toMicros()).i64(range.end().toMicros()).toBytes();
        return await(count(body));
    }

    /** Flushes in-memory cookie changes to disk synchronously; synchronous counterpart of {@link #flush()}. */
    public void persist() {
        await(flush());
    }

    private CompletableFuture<Integer> count(byte[] body) {
        return transport.send(MessageType.COOKIE_DELETE, body).thenApply(response -> {
            requireOk(response);
            return response.reader().i32();
        });
    }

    private static List<Cookie> sorted(List<Cookie> cookies) {
        List<Cookie> copy = new ArrayList<>(cookies);
        copy.sort(ORDER);
        return List.copyOf(copy);
    }

    private <T> T await(CompletableFuture<T> future) {
        if (transport.isReaderThread()) {
            throw new IllegalStateException("Cannot wait synchronously for cookie results on the control-channel reader or event thread; use an asynchronous method instead");
        }
        try {
            return future.get(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for cookie result", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() instanceof CompletionException c && c.getCause() != null ? c.getCause() : e.getCause();
            if (cause instanceof RuntimeException runtime) throw runtime;
            throw new IllegalStateException("Cookie operation failed: " + cause.getMessage(), cause);
        } catch (TimeoutException e) {
            throw new IllegalStateException("Timed out waiting for cookie result", e);
        }
    }

    /**
     * Immediately flushes the cookie store to disk.
     *
     * <p>Usually unnecessary because the browser flushes periodically on its own. Call explicitly
     * before process exit to guarantee persistence, or before inspecting the same cache directory
     * from another process.
     */
    public CompletableFuture<Void> flush() {
        return transport.send(MessageType.COOKIE_FLUSH, new byte[0]).thenAccept(
                CookieStore::requireOk);
    }

    private static Instant millis(long value) {
        return value <= 0 ? null : Instant.ofEpochMilli(value);
    }

    private static void requireOk(Message response) {
        if (response.type() == MessageType.ERROR) {
            throw new CompletionException(
                    new IOException("Host error: " + response.reader().string()));
        }
    }
}
