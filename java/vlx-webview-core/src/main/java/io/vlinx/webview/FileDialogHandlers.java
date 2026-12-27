package io.vlinx.webview;

import io.vlinx.webview.callback.HandlerRegistration;
import io.vlinx.webview.protocol.BodyWriter;
import io.vlinx.webview.protocol.HostChannel;
import io.vlinx.webview.protocol.MessageType;
import io.vlinx.webview.protocol.Results;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;

/** Request table shared by manual and asynchronous file dialog replies; does not block waiting for async UI results. */
final class FileDialogHandlers implements AutoCloseable {
    private final HostChannel channel;
    private final List<Entry> defaults = new ArrayList<>();
    private final Map<Long, Pending> pending = new HashMap<>();
    private Entry explicit;
    /** Per-request handler router (JxBrowser-style typed callbacks): lower priority than an explicit handler, higher than default handlers; returns null when unhandled. */
    private volatile Function<FileDialogRequest, Function<FileDialogRequest, ? extends CompletionStage<List<Path>>>> router;
    private long lastRequestId;
    private boolean closed;

    FileDialogHandlers(HostChannel channel) {
        this.channel = Objects.requireNonNull(channel, "channel");
    }

    CompletableFuture<Void> setHandler(
            Function<FileDialogRequest, ? extends CompletionStage<List<Path>>> handler) {
        Entry replacement = new Entry(null, handler);
        Entry previous;
        List<Pending> invalidated;
        synchronized (this) {
            requireOpen();
            Entry before = selected();
            previous = explicit;
            replacement.fallback = previous;
            explicit = replacement;
            invalidated = changedRequests(before);
        }
        cancelAndReply(invalidated);
        CompletableFuture<Void> ready = configure(new BodyWriter().u8(0));
        synchronized (this) { replacement.ready = ready; }
        if (isClosed()) ready.cancel(false);
        ready.whenComplete((ignored, error) -> {
            if (error == null) {
                synchronized (this) { replacement.fallback = null; }
                return;
            }
            List<Pending> canceled;
            synchronized (this) {
                replacement.configurationFailed = true;
                if (closed || explicit != replacement) return;
                Entry before = selected();
                explicit = availableFallback(previous);
                canceled = changedRequests(before);
            }
            cancelAndReply(canceled);
        });
        return ready;
    }

    HandlerRegistration registerDefault(Object owner,
            Function<FileDialogRequest, ? extends CompletionStage<List<Path>>> handler) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(handler, "handler");
        Entry entry = new Entry(owner, handler);
        Entry previous = null;
        int previousIndex = -1;
        List<Pending> invalidated;
        synchronized (this) {
            requireOpen();
            Entry before = selected();
            for (int i = 0; i < defaults.size(); i++) {
                if (defaults.get(i).owner == owner) {
                    previous = defaults.remove(i);
                    previousIndex = i;
                    break;
                }
            }
            entry.fallback = previous;
            defaults.add(entry);
            invalidated = changedRequests(before);
        }
        cancelAndReply(invalidated);
        Entry replaced = previous;
        int oldIndex = previousIndex;
        CompletableFuture<Void> ready = configure(new BodyWriter().u8(0));
        boolean revoked;
        synchronized (this) {
            entry.ready = ready;
            revoked = closed || entry.revoked || !defaults.contains(entry);
        }
        if (revoked) ready.cancel(false);
        ready.whenComplete((ignored, error) -> {
            if (error == null) {
                synchronized (this) { entry.fallback = null; }
                return;
            }
            List<Pending> canceled;
            synchronized (this) {
                entry.configurationFailed = true;
                if (closed || !defaults.contains(entry)) return;
                Entry before = selected();
                defaults.remove(entry);
                Entry fallback = availableFallback(replaced);
                if (fallback != null && defaults.stream().noneMatch(item -> item.owner == owner)) {
                    defaults.add(Math.min(oldIndex, defaults.size()), fallback);
                }
                canceled = changedRequests(before);
            }
            cancelAndReply(canceled);
        });
        return new HandlerRegistration() {
            @Override public CompletableFuture<Void> ready() { return ready; }
            @Override public void close() { unregister(entry); }
        };
    }

    void setRouter(Function<FileDialogRequest, Function<FileDialogRequest, ? extends CompletionStage<List<Path>>>> router) {
        this.router = router;
    }

    CompletableFuture<Void> setTimeout(Duration timeout) {
        Objects.requireNonNull(timeout, "timeout");
        long millis;
        try { millis = timeout.toMillis(); }
        catch (ArithmeticException error) { throw new IllegalArgumentException("File dialog timeout out of range", error); }
        if (millis <= 0 || millis > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("File dialog timeout must be in 1..2147483647 ms");
        }
        synchronized (this) { requireOpen(); }
        return configure(new BodyWriter().u8(1).i64(millis));
    }

    private CompletableFuture<Void> configure(BodyWriter body) {
        try {
            return channel.send(MessageType.FILE_DIALOG_CONFIG, body.toBytes()).thenAccept(message -> {
                Results.ok(message);
                if (message.type() != MessageType.OK) {
                    throw new io.vlinx.webview.protocol.ProtocolException("Did not receive OK response for file dialog configuration");
                }
            });
        } catch (Throwable error) {
            return CompletableFuture.failedFuture(error);
        }
    }

    private void unregister(Entry entry) {
        List<Pending> invalidated;
        synchronized (this) {
            entry.revoked = true;
            Entry before = selected();
            defaults.remove(entry);
            invalidated = changedRequests(before);
        }
        // Revoke the owner before canceling ready so a failed rollback does not re-insert a revoked registration.
        if (entry.ready != null) entry.ready.cancel(false);
        cancelAndReply(invalidated);
    }

    private Entry selected() {
        return explicit != null && explicit.handler != null ? explicit
                : defaults.isEmpty() ? null : defaults.get(defaults.size() - 1);
    }

    private Entry selectedFor(FileDialogRequest request) {
        if (explicit != null && explicit.handler != null) return explicit;
        var routing = router;
        var routed = routing == null ? null : routing.apply(request);
        return routed != null ? new Entry(routing, routed) : selected();
    }

    private static Entry availableFallback(Entry entry) {
        while (entry != null && (entry.revoked || entry.configurationFailed)) entry = entry.fallback;
        return entry;
    }

    private synchronized boolean isClosed() { return closed; }

    private List<Pending> changedRequests(Entry before) {
        if (before == selected()) return List.of();
        return pending.values().stream().filter(item -> item.entry == before).toList();
    }

    private void cancelAndReply(List<Pending> requests) {
        for (Pending request : requests) finish(request, List.of(), true, true);
    }

    void dispatch(FileDialogRequest request) {
        Pending operation;
        synchronized (this) {
            if (closed || request.dialogId() <= lastRequestId) return;
            lastRequestId = request.dialogId();
            operation = new Pending(request, selectedFor(request));
            pending.put(request.dialogId(), operation);
        }
        // Keep manual completion available when no handler is registered; the host still enforces the request timeout.
        if (operation.entry == null) return;
        synchronized (this) {
            if (pending.get(request.dialogId()) != operation) return;
        }
        try {
            CompletionStage<List<Path>> stage = operation.entry.handler.apply(request);
            if (stage == null) {
                finish(operation, List.of(), true, false);
                return;
            }
            boolean stale;
            synchronized (this) {
                stale = pending.get(request.dialogId()) != operation;
                if (!stale) operation.stage = stage;
            }
            if (stale) {
                cancel(stage);
                return;
            }
            stage.whenComplete((paths, error) -> {
                List<Path> result;
                try { result = error == null && paths != null ? validatedPaths(operation, paths) : List.of(); }
                catch (RuntimeException invalid) { result = List.of(); }
                finish(operation, result, true, false);
            });
        } catch (Throwable error) {
            finish(operation, List.of(), true, false);
        }
    }

    CompletableFuture<Void> complete(long id, List<Path> paths) {
        Pending operation;
        synchronized (this) { operation = pending.get(id); }
        if (operation == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("File dialog request has already been answered or invalidated"));
        }
        List<Path> result = validatedPaths(operation, paths);
        if (!finish(operation, result, true, true)) {
            return CompletableFuture.failedFuture(new IllegalStateException("File dialog request has already been answered or invalidated"));
        }
        return operation.result;
    }

    private List<Path> validatedPaths(Pending operation, List<Path> paths) {
        Objects.requireNonNull(paths, "paths");
        if (paths.size() > 4096 || (!operation.request.mode().allowsMultiple() && paths.size() > 1)) {
            throw new IllegalArgumentException("Number of selected paths does not match the file dialog mode");
        }
        return paths.stream().map(path -> Objects.requireNonNull(path, "path").toAbsolutePath()).toList();
    }

    /** Marks the request as terminated by the host so late UI replies are not sent. */
    void invalidate(long id) {
        Pending operation;
        synchronized (this) { operation = pending.get(id); }
        if (operation != null) finish(operation, List.of(), false, true);
    }

    private boolean finish(Pending operation, List<Path> paths, boolean send, boolean cancelStage) {
        CompletionStage<?> stage;
        synchronized (this) {
            if (pending.get(operation.request.dialogId()) != operation) return false;
            pending.remove(operation.request.dialogId());
            stage = operation.stage;
            send &= !closed;
        }
        if (cancelStage && stage != null) cancel(stage);
        if (!send) {
            operation.result.cancel(false);
            return true;
        }
        BodyWriter writer = new BodyWriter().i64(operation.request.dialogId()).i32(paths.size());
        for (Path path : paths) writer.string(path.toString());
        try {
            channel.send(MessageType.FILE_DIALOG_RESULT, writer.toBytes()).thenAccept(Results::ok)
                    .whenComplete((ignored, error) -> {
                        if (error == null) operation.result.complete(null);
                        else operation.result.completeExceptionally(error);
                    });
        } catch (Throwable error) {
            operation.result.completeExceptionally(error);
        }
        return true;
    }

    @Override public void close() {
        List<Pending> requests;
        List<Entry> entries;
        synchronized (this) {
            if (closed) return;
            closed = true;
            requests = List.copyOf(pending.values());
            entries = new ArrayList<>(defaults);
            if (explicit != null) entries.add(explicit);
            defaults.clear();
            explicit = null;
        }
        for (Pending request : requests) finish(request, List.of(), false, true);
        for (Entry entry : entries) if (entry.ready != null) entry.ready.cancel(false);
    }

    private void requireOpen() {
        if (closed) throw new IllegalStateException("File dialog service is closed");
    }

    private static void cancel(CompletionStage<?> stage) {
        try { stage.toCompletableFuture().cancel(false); }
        catch (RuntimeException ignored) { /* Custom CompletionStage implementations may not support cancellation. */ }
    }

    private static final class Entry {
        private final Object owner;
        private final Function<FileDialogRequest, ? extends CompletionStage<List<Path>>> handler;
        private CompletableFuture<Void> ready;
        private boolean revoked;
        private boolean configurationFailed;
        private Entry fallback;
        private Entry(Object owner, Function<FileDialogRequest, ? extends CompletionStage<List<Path>>> handler) {
            this.owner = owner;
            this.handler = handler;
        }
    }

    private static final class Pending {
        private final FileDialogRequest request;
        private final Entry entry;
        private final CompletableFuture<Void> result = new io.vlinx.webview.protocol.UiAwareFuture<>();
        private CompletionStage<List<Path>> stage;
        private Pending(FileDialogRequest request, Entry entry) {
            this.request = request;
            this.entry = entry;
        }
    }
}
