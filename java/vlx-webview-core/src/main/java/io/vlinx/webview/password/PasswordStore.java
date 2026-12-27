package io.vlinx.webview.password;

import io.vlinx.webview.protocol.BodyWriter;
import io.vlinx.webview.protocol.HostChannel;
import io.vlinx.webview.protocol.MessageType;
import io.vlinx.webview.protocol.Results;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

/**
 * Manages saved login credentials, obtained via {@code browser.passwordStore()} or {@code profile.passwordStore()}.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.password.PasswordStore}.
 *
 * <pre>{@code
 * browser.passwordStore().add("https://example.com/login", "alice", "hunter2").join();
 * List<PasswordRecord> saved = browser.passwordStore().allSaved().join();
 * }</pre>
 *
 * <p>Async writes to the password store are committed asynchronously: completion of the future returned by
 * {@link #add(String, String, String)} indicates that the request was delivered to the engine, not necessarily
 * flushed to storage yet. An immediate async read may not see it until a brief moment later; synchronous methods
 * wait for visibility automatically.
 */
public final class PasswordStore implements io.vlinx.webview.profile.ProfileService {

    /** The owning profile; see {@link io.vlinx.webview.profile.ProfileService}. */
    private volatile io.vlinx.webview.profile.Profile owningProfile;

    @Override
    public io.vlinx.webview.profile.Profile profile() {
        return owningProfile;
    }

    /** Sets the owning profile. <b>Internal use only.</b> */
    public void profile(io.vlinx.webview.profile.Profile profile) {
        this.owningProfile = profile;
    }


    private static final int OP_ALL = 8;
    private static final int OP_ADD = 9;
    private static final int OP_REMOVE = 10;
    private static final int OP_REMOVE_BY_URL = 11;
    private static final int OP_CLEAR = 12;

    private final HostChannel channel;

    public PasswordStore(HostChannel channel) {
        this.channel = channel;
    }

    private volatile java.util.function.BooleanSupplier forbidden = () -> false;

    /** Configures the predicate guarding threads on which synchronous waiting is forbidden. <b>Internal use only</b>, set by {@code Browser}. */
    public void blockingGuard(java.util.function.BooleanSupplier guard) {
        this.forbidden = java.util.Objects.requireNonNull(guard, "guard");
    }

    private <T> T await(CompletableFuture<T> future, String what) {
        return io.vlinx.webview.protocol.SyncWait.await(future, forbidden, what);
    }

    /** Password store writes persist asynchronously: polls up to 5 seconds until the change becomes visible. */
    private void settle(java.util.function.Predicate<List<PasswordRecord>> visible) {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
        while (!visible.test(all())) {
            if (System.nanoTime() > deadline) return;
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /**
     * Saves a login record and waits until it becomes readable.
     * Corresponds to JxBrowser's {@code add(PasswordRecord)}.
     *
     * @throws NullPointerException     if {@code record} is {@code null}
     * @throws IllegalArgumentException if the password is empty (the engine rejects empty passwords)
     */
    public void add(PasswordRecord record) {
        java.util.Objects.requireNonNull(record, "record");
        await(add(record.url(), record.login(), record.password()), "save password");
        settle(records -> records.contains(record));
    }

    /** Returns all records, including "never save" entries. */
    public List<PasswordRecord> all() {
        return await(allAsync(), "read passwords");
    }

    /** Returns all saved credential records (excluding "never save" entries). */
    public List<PasswordRecord> allSaved() {
        return await(allSavedAsync(), "read passwords");
    }

    /** Returns all sites marked as "never save". */
    public List<PasswordRecord> allNeverSaved() {
        return await(allNeverSavedAsync(), "read passwords");
    }

    /**
     * Removes a record and waits until it is no longer returned by queries.
     *
     * @throws NullPointerException if {@code record} is {@code null}
     */
    public void remove(PasswordRecord record) {
        java.util.Objects.requireNonNull(record, "record");
        await(removeAsync(record), "remove password");
        settle(records -> !records.contains(record));
    }

    /**
     * Removes all records sharing the same origin (scheme, host, and port) as the given URL.
     * Corresponds to JxBrowser's {@code removeByUrl}.
     *
     * @throws IllegalArgumentException if {@code url} is null/blank, malformed, missing a host, or not {@code http}/{@code https}
     */
    public void removeByUrl(String url) {
        if (url == null || url.isBlank()) throw new IllegalArgumentException("url must not be null, empty or blank");
        java.net.URI uri;
        try {
            uri = new java.net.URI(url);
        } catch (java.net.URISyntaxException e) {
            throw new IllegalArgumentException("Invalid URL: " + url, e);
        }
        if (uri.getScheme() == null || uri.getHost() == null) throw new IllegalArgumentException("Invalid URL: " + url);
        String scheme = uri.getScheme().toLowerCase(java.util.Locale.ROOT);
        int defaultPort = switch (scheme) {
            case "http" -> 80;
            case "https" -> 443;
            default -> throw new IllegalArgumentException("Unsupported scheme: " + scheme);
        };
        String origin = scheme + "://" + uri.getHost().toLowerCase(java.util.Locale.ROOT) + ":"
                + (uri.getPort() == -1 ? defaultPort : uri.getPort());
        List<PasswordRecord> matching = all().stream().filter(record -> origin.equals(originOf(record.url()))).toList();
        for (PasswordRecord record : matching) await(removeAsync(record), "remove password");
        settle(records -> records.stream().noneMatch(record -> origin.equals(originOf(record.url()))));
    }

    private static String originOf(String url) {
        try {
            java.net.URI uri = new java.net.URI(url);
            if (uri.getScheme() == null || uri.getHost() == null) return "";
            String scheme = uri.getScheme().toLowerCase(java.util.Locale.ROOT);
            int port = uri.getPort() != -1 ? uri.getPort() : "https".equals(scheme) ? 443 : "http".equals(scheme) ? 80 : -1;
            return scheme + "://" + uri.getHost().toLowerCase(java.util.Locale.ROOT) + ":" + port;
        } catch (java.net.URISyntaxException e) {
            return "";
        }
    }

    /** Clears all records and waits until the password store is empty. */
    public void clear() {
        clear(io.vlinx.webview.time.TimeRange.FULL);
    }

    /**
     * Clears records saved within the specified time range.
     *
     * @throws NullPointerException if {@code range} is {@code null}
     */
    public void clear(io.vlinx.webview.time.TimeRange range) {
        java.util.Objects.requireNonNull(range, "range");
        boolean full = range.start().toMicros() == 0 && range.end().toMicros() == io.vlinx.webview.time.Timestamp.MAX.toMicros();
        await(clear(range.start().toMicros() == 0 ? null : java.time.Instant.ofEpochMilli(range.start().toMillis()),
                full || range.end().toMicros() == io.vlinx.webview.time.Timestamp.MAX.toMicros() ? null : java.time.Instant.ofEpochMilli(range.end().toMillis())),
                "clear passwords");
        if (full) settle(List::isEmpty);
    }

    /**
     * Asynchronously saves a login entry.
     *
     * @throws IllegalArgumentException if {@code password} is an empty string (thrown before sending the request)
     */
    public CompletableFuture<Boolean> add(String url, String login, String password) {
        if ("".equals(password)) {
            throw new IllegalArgumentException("Saved password must not be empty");
        }
        Map<String, String> record = new LinkedHashMap<>();
        record.put("url", url);
        record.put("login", login);
        record.put("password", password);
        record.put("blocked", "false");
        return send(OP_ADD, record);
    }

    /** Asynchronously records a "never save passwords for this site" entry. */
    public CompletableFuture<Boolean> addNeverSaved(String url) {
        Map<String, String> record = new LinkedHashMap<>();
        record.put("url", url);
        record.put("login", "");
        record.put("password", "");
        record.put("blocked", "true");
        return send(OP_ADD, record);
    }

    /** Asynchronously returns all records, including "never save" entries. */
    public CompletableFuture<List<PasswordRecord>> allAsync() {
        return channel.send(MessageType.AUTOFILL, new BodyWriter().u8(OP_ALL).toBytes())
                .thenApply(Results::records)
                .thenApply(PasswordStore::toRecords);
    }

    /** Asynchronously returns all saved credential records. */
    public CompletableFuture<List<PasswordRecord>> allSavedAsync() {
        return allAsync().thenApply(records -> records.stream()
                .filter(record -> !record.blocked())
                .collect(Collectors.toList()));
    }

    /** Asynchronously returns all sites marked as "never save". */
    public CompletableFuture<List<PasswordRecord>> allNeverSavedAsync() {
        return allAsync().thenApply(records -> records.stream()
                .filter(PasswordRecord::blocked)
                .collect(Collectors.toList()));
    }

    /** Asynchronously removes a single record. */
    public CompletableFuture<Void> removeAsync(PasswordRecord record) {
        return channel.send(MessageType.AUTOFILL, new BodyWriter().u8(OP_REMOVE)
                        .string(record.url()).string(record.login()).toBytes())
                .thenAccept(Results::ok);
    }

    /** Asynchronously removes all records matching the given URL. */
    public CompletableFuture<Void> removeByUrlAsync(String url) {
        return channel.send(MessageType.AUTOFILL,
                        new BodyWriter().u8(OP_REMOVE_BY_URL).string(url).toBytes())
                .thenAccept(Results::ok);
    }

    /** Asynchronously clears all records. */
    public CompletableFuture<Void> clearAsync() {
        return clear(null, null);
    }

    /**
     * Asynchronously clears records saved within the given time interval. Passing {@code null} for both bounds clears all records.
     *
     * @param from start timestamp (inclusive), or {@code null} for no lower bound
     * @param to   end timestamp (exclusive), or {@code null} for no upper bound
     */
    public CompletableFuture<Void> clear(Instant from, Instant to) {
        double begin = from == null ? 0 : from.toEpochMilli() / 1000.0;
        double end = to == null ? 0 : to.toEpochMilli() / 1000.0;
        return channel.send(MessageType.AUTOFILL,
                        new BodyWriter().u8(OP_CLEAR).f64(begin).f64(end).toBytes())
                .thenAccept(Results::ok);
    }

    private CompletableFuture<Boolean> send(int op, Map<String, String> record) {
        BodyWriter writer = new BodyWriter().u8(op);
        Results.writeRecord(writer, record);
        return channel.send(MessageType.AUTOFILL, writer.toBytes()).thenApply(Results::bool);
    }

    private static List<PasswordRecord> toRecords(List<Map<String, String>> records) {
        List<PasswordRecord> result = new ArrayList<>(records.size());
        for (Map<String, String> record : records) {
            result.add(new PasswordRecord(
                    record.getOrDefault("url", ""),
                    record.getOrDefault("login", ""),
                    "true".equals(record.get("blocked"))));
        }
        return result;
    }
}
