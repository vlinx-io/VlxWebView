package io.vlinx.webview.frame;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/**
 * Access to a frame's {@code localStorage} or {@code sessionStorage}, obtained from
 * {@code frame.localStorage()} or {@code frame.sessionStorage()}.
 *
 * <pre>{@code
 * frame.localStorage().putItem("token", "abc");
 * String token = frame.localStorage().item("token").orElse(null);
 * }</pre>
 *
 * <h2>Behavior Notes</h2>
 *
 * <p><b>Both synchronous and asynchronous ({@code *Async}) methods are provided.</b> Because Web
 * Storage resides in the render process, each read or write performs an inter-process round trip.
 *
 * <p><b>Operations fail before a page with a valid origin is loaded.</b> Web Storage is bound to
 * the document's security origin.
 *
 * <p>Opaque origins such as {@code about:blank} and {@code data:} URLs disallow storage in Chromium
 * and throw a {@code SecurityError}; the same applies when {@code localStorage} is disabled via
 * {@code BrowserSettings.Builder.localStorageEnabled(false)}.
 */
public final class WebStorage {

    private final Function<String, CompletableFuture<Object>> eval;
    private final String name;

    /** Constructed by {@link Frame}; callers should not instantiate directly. */
    private final java.util.function.BooleanSupplier mustNotBlock;

    WebStorage(Function<String, CompletableFuture<Object>> eval, String name, java.util.function.BooleanSupplier mustNotBlock) {
        this.eval = eval;
        this.name = name;
        this.mustNotBlock = mustNotBlock;
    }

    /** Asynchronously returns the number of entries stored. */
    public CompletableFuture<Integer> lengthAsync() {
        return eval(name + ".length").thenApply(value -> ((Number) value).intValue());
    }

    /** Asynchronously returns the key at {@code index}. Throws {@link IllegalArgumentException} if negative or out of bounds. */
    public CompletableFuture<Optional<String>> keyAsync(int index) {
        if (index < 0) {
            throw new IllegalArgumentException("Storage index must not be negative: " + index);
        }
        return eval(name + ".key(" + index + ")")
                .thenApply(value -> {
                    // Storage.key returns null for out-of-bounds indices in a single page call without a separate length read.
                    if (value == null) {
                        throw new IllegalArgumentException("Storage index out of bounds: " + index);
                    }
                    return Optional.of((String) value);
                });
    }

    /** Asynchronously reads the value associated with {@code key}, or empty if absent. */
    public CompletableFuture<Optional<String>> itemAsync(String key) {
        return eval(name + ".getItem(" + quote(key) + ")")
                .thenApply(value -> Optional.ofNullable((String) value));
    }

    /**
     * Asynchronously writes a key-value entry.
     *
     * <p>Web Storage enforces a per-origin quota (typically around 5 MB); exceeding it causes the
     * browser to throw {@code QuotaExceededError}, completing the returned future exceptionally.
     */
    public CompletableFuture<Void> putItemAsync(String key, String value) {
        return eval(name + ".setItem(" + quote(key) + ", " + quote(value) + ")")
                .thenApply(ignored -> null);
    }

    /** Asynchronously removes {@code key}; no-op if the key does not exist. */
    public CompletableFuture<Void> removeItemAsync(String key) {
        return eval(name + ".removeItem(" + quote(key) + ")").thenApply(ignored -> null);
    }

    /** Asynchronously clears all entries. */
    public CompletableFuture<Void> clearAsync() {
        return eval(name + ".clear()").thenApply(ignored -> null);
    }

    /** Asynchronously checks whether {@code key} exists. */
    public CompletableFuture<Boolean> containsAsync(String key) {
        return eval(name + ".getItem(" + quote(key) + ") !== null")
                .thenApply(value -> Boolean.TRUE.equals(value));
    }

    // ---------------------------------------------------------------- Synchronous API

    /** Returns the number of entries synchronously. */
    public int length() {
        return await(lengthAsync());
    }

    /** Returns the key at {@code index} synchronously; throws {@link IllegalArgumentException} if out of bounds. */
    public Optional<String> key(int index) {
        return await(keyAsync(index));
    }

    /** Reads the value for {@code key} synchronously, or empty if absent. */
    public Optional<String> item(String key) {
        return await(itemAsync(key));
    }

    /** Writes a key-value entry synchronously; throws if the storage quota is exceeded. */
    public void putItem(String key, String value) {
        await(putItemAsync(key, value));
    }

    /** Removes {@code key} synchronously. */
    public void removeItem(String key) {
        await(removeItemAsync(key));
    }

    /** Clears all entries synchronously. */
    public void clear() {
        await(clearAsync());
    }

    /** Returns whether {@code key} exists synchronously. */
    public boolean contains(String key) {
        return await(containsAsync(key));
    }

    private <T> T await(CompletableFuture<T> future) {
        if (mustNotBlock.getAsBoolean()) {
            throw new IllegalStateException("Cannot block synchronously waiting for WebStorage result on the control channel reader thread or event thread; use the *Async method instead");
        }
        try {
            return future.get(30, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for WebStorage result", e);
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable cause = e.getCause() instanceof java.util.concurrent.CompletionException c && c.getCause() != null ? c.getCause() : e.getCause();
            if (cause instanceof RuntimeException runtime) throw runtime;
            throw new IllegalStateException("WebStorage operation failed: " + cause.getMessage(), cause);
        } catch (java.util.concurrent.TimeoutException e) {
            throw new IllegalStateException("Timed out waiting for WebStorage result", e);
        }
    }

    private CompletableFuture<Object> eval(String expression) {
        // Wrap in an IIFE so void calls like setItem return a well-defined completion,
        // and any SecurityError thrown when storage is unavailable propagates to the future.
        return eval.apply("(function(){ return " + expression + "; })()");
    }

    /** Escapes a string as a double-quoted JavaScript string literal. */
    private static String quote(String text) {
        StringBuilder sb = new StringBuilder(text.length() + 2);
        sb.append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20 || c == '\u2028' || c == '\u2029') {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.append('"').toString();
    }
}
