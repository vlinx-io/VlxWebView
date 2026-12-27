package io.vlinx.webview.protocol;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/**
 * <b>For internal use</b>: a {@link CompletableFuture} that pumps UI events when blocked on a
 * registered UI thread.
 *
 * <p>In windowed rendering mode, the browser's native window is reparented inside a Java UI window.
 * On platforms such as Windows, this attaches the host UI thread's input queue to the Java UI
 * thread: creating or closing native windows in the host may require the Java UI thread to process
 * pending window messages. If the Java UI thread simply blocked inside {@code get()}, both threads
 * would deadlock until timeout.
 *
 * <p>UI toolkit integrations call {@link #registerPump} to register their thread's event loop; on a
 * registered thread, {@code get} and {@code join} pump UI messages while waiting (similar to a
 * nested modal dialog loop). Unregistered threads and off-screen rendering retain standard
 * {@link CompletableFuture} blocking behavior. Dependent stages derived via {@code thenApply}, etc.
 * inherit this class automatically.
 */
public final class UiAwareFuture<T> extends CompletableFuture<T> {

    /** UI thread event pump that processes pending UI messages until {@code done} returns {@code true}. */
    @FunctionalInterface
    public interface Pump {
        void runUntil(BooleanSupplier done);
    }

    private static final Map<Thread, Pump> PUMPS = new ConcurrentHashMap<>();

    /** Registers {@code pump} for {@code uiThread}; closing the returned handle unregisters it. */
    public static AutoCloseable registerPump(Thread uiThread, Pump pump) {
        PUMPS.put(uiThread, pump);
        return () -> PUMPS.remove(uiThread, pump);
    }

    @Override
    public <U> CompletableFuture<U> newIncompleteFuture() {
        return new UiAwareFuture<>();
    }

    @Override
    public T get() throws InterruptedException, ExecutionException {
        Pump pump = pumpForCurrentThread();
        if (pump != null) pump.runUntil(this::isDone);
        return super.get();
    }

    @Override
    public T get(long timeout, TimeUnit unit) throws InterruptedException, ExecutionException, TimeoutException {
        Pump pump = pumpForCurrentThread();
        if (pump == null) return super.get(timeout, unit);
        // Clamp duration to prevent System.nanoTime() addition overflow.
        long deadline = System.nanoTime() + Math.min(unit.toNanos(timeout), Long.MAX_VALUE / 2);
        pump.runUntil(() -> isDone() || System.nanoTime() - deadline >= 0);
        if (!isDone()) throw new TimeoutException();
        return super.get();
    }

    @Override
    public T join() {
        Pump pump = pumpForCurrentThread();
        if (pump != null) pump.runUntil(this::isDone);
        return super.join();
    }

    private Pump pumpForCurrentThread() {
        return isDone() ? null : PUMPS.get(Thread.currentThread());
    }
}
