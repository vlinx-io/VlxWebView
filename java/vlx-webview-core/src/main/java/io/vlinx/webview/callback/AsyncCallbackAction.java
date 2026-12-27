package io.vlinx.webview.callback;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Response action for an asynchronous callback, corresponding to JxBrowser's {@code com.teamdev.jxbrowser.callback.AsyncCallbackAction}.
 * Each action may be responded to at most once; once completed, {@link #isClosed()} returns {@code true} and
 * subsequent attempts throw {@link IllegalStateException}.
 */
public abstract class AsyncCallbackAction<R> {

    private final Consumer<R> consumer;
    private final AtomicBoolean closed = new AtomicBoolean();

    protected AsyncCallbackAction(Consumer<R> consumer) {
        this.consumer = Objects.requireNonNull(consumer, "consumer");
    }

    /** Returns {@code true} if a response has already been sent (or the request has been invalidated). */
    public final boolean isClosed() {
        return closed.get();
    }

    /** Common entry point invoked by response methods in subclasses. */
    protected final void respond(R response) {
        if (!closed.compareAndSet(false, true)) {
            throw new IllegalStateException("Callback action has already been responded to");
        }
        consumer.accept(response);
    }

    /** Invoked by the framework when the request becomes invalid (canceled, timed out, or browser closed); subsequent responses throw an exception. */
    final void invalidate() {
        closed.set(true);
    }

    /** Internal framework helper to mark an action as invalidated from another package. */
    public static void invalidate(AsyncCallbackAction<?> action) {
        action.invalidate();
    }
}
