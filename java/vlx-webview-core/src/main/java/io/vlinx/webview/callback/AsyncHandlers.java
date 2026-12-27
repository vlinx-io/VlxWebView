package io.vlinx.webview.callback;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;

/** Internal callback coordinator. Feature packages encode domain-specific responses; this class manages handler selection, timeouts, and single-shot completion. */
public final class AsyncHandlers<Q, R> implements AutoCloseable {
    private static final ScheduledThreadPoolExecutor TIMER = createTimer();

    private static ScheduledThreadPoolExecutor createTimer() {
        ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1, task -> {
            Thread thread = new Thread(task, "vlx-callback-timeouts");
            thread.setDaemon(true);
            return thread;
        });
        timer.setRemoveOnCancelPolicy(true);
        return timer;
    }
    private final Function<Boolean, CompletableFuture<Void>> configure;
    private final R fallback;
    private final Function<Q, R> errorFallback;
    private final List<Entry<Q, R>> defaults = new ArrayList<>();
    private final Map<Long, Pending> pending = new LinkedHashMap<>();
    // Coalesce contiguous request IDs into intervals to prevent duplicate completions and unbounded history growth.
    private final TreeMap<Long, Long> received = new TreeMap<>();
    private Entry<Q, R> explicit;
    /** Per-request handler routing layer (for JxBrowser-style typed callbacks); returning null delegates the request downstream. */
    private Function<Q, Function<Q, ? extends CompletionStage<R>>> router;
    private boolean routerActive;
    private Duration timeout = Duration.ofMinutes(2);
    private boolean closed;

    public AsyncHandlers(Function<Boolean, CompletableFuture<Void>> configure, R fallback) {
        this(configure, fallback, request -> fallback);
    }

    /** Handler exceptions can choose a response per request; cancellation, timeout, and owner invalidation still use the standard fallback response. */
    public AsyncHandlers(Function<Boolean, CompletableFuture<Void>> configure, R fallback,
            Function<Q, R> errorFallback) {
        this.configure = Objects.requireNonNull(configure);
        this.fallback = fallback;
        this.errorFallback = Objects.requireNonNull(errorFallback);
    }

    public synchronized void setTimeout(Duration timeout) {
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isNegative() || timeout.isZero() || timeout.toMillis() <= 0) {
            throw new IllegalArgumentException("Callback timeout must be at least 1 millisecond");
        }
        this.timeout = timeout;
    }

    public synchronized CompletableFuture<Void> setHandler(Function<Q, ? extends CompletionStage<R>> handler) {
        requireOpen();
        Entry<Q, R> old = selected();
        explicit = handler == null ? null : new Entry<>(null, handler);
        cancelChanged(old);
        return configure.apply(selected() != null || routerActive);
    }

    /**
     * Installs a per-request handler routing layer: lower priority than an explicit handler set via {@link #setHandler},
     * and higher priority than default handlers registered via {@link #register}. Returning {@code null} for a request
     * falls through to the default handler as usual. Inactive when {@code active} is {@code false}.
     */
    public synchronized CompletableFuture<Void> setRouter(Function<Q, Function<Q, ? extends CompletionStage<R>>> router,
                                                         boolean active) {
        requireOpen();
        this.router = router;
        this.routerActive = active && router != null;
        return configure.apply(selected() != null || routerActive);
    }

    public synchronized HandlerRegistration register(Object owner, Function<Q, ? extends CompletionStage<R>> handler) {
        requireOpen();
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(handler, "handler");
        Entry<Q, R> old = selected();
        defaults.removeIf(entry -> entry.owner == owner);
        Entry<Q, R> entry = new Entry<>(owner, handler);
        defaults.add(entry);
        cancelChanged(old);
        CompletableFuture<Void> ready = configure.apply(selected() != null || routerActive);
        return new HandlerRegistration() {
            @Override public CompletableFuture<Void> ready() { return ready; }
            @Override public void close() { unregister(entry); }
        };
    }

    private synchronized void unregister(Entry<Q, R> entry) {
        if (closed || !defaults.contains(entry)) return;
        Entry<Q, R> old = selected();
        defaults.remove(entry);
        cancelChanged(old);
        configure.apply(selected() != null || routerActive);
    }

    private Entry<Q, R> selectedFor(Q request) {
        if (explicit != null) return explicit;
        if (routerActive) {
            Function<Q, ? extends CompletionStage<R>> routed = router.apply(request);
            if (routed != null) return new Entry<>(router, routed);
        }
        return defaults.isEmpty() ? null : defaults.get(defaults.size() - 1);
    }

    private Entry<Q, R> selected() {
        return explicit != null ? explicit : defaults.isEmpty() ? null : defaults.get(defaults.size() - 1);
    }

    private void cancelChanged(Entry<Q, R> old) {
        if (old == selected()) return;
        for (Pending request : List.copyOf(pending.values())) {
            if (request.entry == old) request.finish(fallback, true, true);
        }
    }

    /** Dispatches without waiting for the handler result. Duplicate request IDs are ignored, and the reply consumer is invoked at most once. */
    public void dispatch(long id, Q request, Consumer<R> reply) {
        Pending operation;
        synchronized (this) {
            if (closed || !remember(id)) return;
            operation = new Pending(id, selectedFor(request), reply);
            pending.put(id, operation);
            operation.timer = TIMER.schedule(() -> operation.finish(fallback, true, true),
                    timeout.toMillis(), TimeUnit.MILLISECONDS);
        }
        if (operation.entry == null) {
            operation.finish(fallback, true, false);
            return;
        }
        try {
            CompletionStage<R> stage = operation.entry.handler.apply(request);
            if (stage == null) {
                operation.finish(fallback, true, false);
            } else {
                synchronized (this) {
                    operation.stage = stage;
                    if (operation.done) {
                        cancel(stage);
                        return;
                    }
                }
                stage.whenComplete((result, error) -> operation.finish(
                        error != null ? stageFailureResponse(request, error)
                                : result != null ? result : fallback, true, false));
            }
        } catch (Throwable error) {
            operation.finish(exceptionResponse(request), true, false);
        }
    }

    private R stageFailureResponse(Q request, Throwable error) {
        while ((error instanceof java.util.concurrent.CompletionException
                || error instanceof java.util.concurrent.ExecutionException) && error.getCause() != null) {
            error = error.getCause();
        }
        if (error instanceof java.util.concurrent.CancellationException) return fallback;
        return exceptionResponse(request);
    }

    // A CancellationException thrown synchronously by a handler is treated as a callback exception; only CompletionStage cancellation uses the standard fallback response.
    private R exceptionResponse(Q request) {
        R response = errorFallback.apply(request);
        return response != null ? response : fallback;
    }

    private boolean remember(long id) {
        Map.Entry<Long, Long> before = received.floorEntry(id);
        if (before != null && before.getValue() >= id) return false;
        long start = id, end = id;
        if (before != null && before.getValue() != Long.MAX_VALUE && before.getValue() + 1 == id) {
            start = before.getKey();
            received.remove(start);
        }
        Map.Entry<Long, Long> after = received.ceilingEntry(id);
        if (after != null && id != Long.MAX_VALUE && after.getKey() == id + 1) {
            end = after.getValue();
            received.remove(after.getKey());
        }
        received.put(start, end);
        return true;
    }

    /** The host has canceled this request: cancel any pending async UI stage without sending a stale reply. */
    public synchronized void invalidate(long id) {
        Pending operation = pending.get(id);
        if (operation != null) operation.finish(fallback, false, true);
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        for (Pending operation : List.copyOf(pending.values())) operation.finish(fallback, false, true);
        defaults.clear();
        received.clear();
        explicit = null;
    }

    private void requireOpen() {
        if (closed) throw new IllegalStateException("Browser callback service is closed");
    }

    private static void cancel(CompletionStage<?> stage) {
        try { stage.toCompletableFuture().cancel(false); }
        catch (UnsupportedOperationException ignored) { /* Custom stages may not support cancellation. */ }
    }

    private record Entry<Q, R>(Object owner, Function<Q, ? extends CompletionStage<R>> handler) {}

    private final class Pending {
        private final long id;
        private final Entry<Q, R> entry;
        private final Consumer<R> reply;
        private CompletionStage<R> stage;
        private ScheduledFuture<?> timer;
        private boolean done;

        private Pending(long id, Entry<Q, R> entry, Consumer<R> reply) {
            this.id = id;
            this.entry = entry;
            this.reply = reply;
        }

        private void finish(R result, boolean send, boolean cancelStage) {
            synchronized (AsyncHandlers.this) {
                if (done) return;
                done = true;
                pending.remove(id);
                if (timer != null) timer.cancel(false);
                if (cancelStage && stage != null) cancel(stage);
                if (send && !closed) reply.accept(result);
            }
        }
    }
}
