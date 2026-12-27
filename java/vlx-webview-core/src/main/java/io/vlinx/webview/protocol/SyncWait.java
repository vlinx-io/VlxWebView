package io.vlinx.webview.protocol;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/** <b>For internal use</b>: waits synchronously for a host response, following the same threading rules as synchronous methods on {@code Browser}. */
public final class SyncWait {

    /**
     * Waits up to 30 seconds for {@code future} to complete.
     *
     * @param forbidden supplier returning {@code true} when blocking is disallowed on the current thread (control channel reader thread or event thread)
     * @throws IllegalStateException if blocking is disallowed on the current thread, or if waiting is interrupted or times out
     */
    public static <T> T await(CompletableFuture<T> future, BooleanSupplier forbidden, String what) {
        if (forbidden.getAsBoolean()) {
            throw new IllegalStateException("Cannot block waiting for " + what + " on the control channel reader thread or event thread; use the async method instead");
        }
        try {
            return future.get(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for " + what, e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() instanceof CompletionException c && c.getCause() != null ? c.getCause() : e.getCause();
            if (cause instanceof RuntimeException runtime) throw runtime;
            throw new IllegalStateException(what + " failed: " + cause.getMessage(), cause);
        } catch (TimeoutException e) {
            throw new IllegalStateException("Timed out waiting for " + what, e);
        }
    }

    private SyncWait() {
    }
}
