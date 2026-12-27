package io.vlinx.webview.js;

import java.util.concurrent.CompletableFuture;

/**
 * Transport channel between {@link JsObject} handles and the native host. <b>Internal interface</b>
 * implemented by {@code Browser}; not intended for direct application use.
 */
public interface JsTransport {

    /**
     * Executes an operation on an object handle; see {@link JsObjects} for operation codes.
     *
     * @param args arguments encoded as JS values: primitives, {@code byte[]}, {@link JsObject}, or accessible Java objects
     * @return future completing with the decoded Java value (objects as {@link JsObject} subclasses),
     *         or exceptionally with {@link io.vlinx.webview.JsException} if JavaScript throws
     */
    CompletableFuture<Object> objectOp(long handle, int op, String name, Object... args);

    /** Dedicated path for synchronous object APIs: completes the waiter inline to avoid deadlocking on the event executor. */
    default CompletableFuture<Object> objectOpInline(long handle, int op, String name, Object... args) {
        return objectOp(handle, op, name, args);
    }

    /** Cancels a Promise subscription whose registration failed before completion. */
    default void unsubscribePromise(long subscription) {}

    /** Returns whether the handle still belongs to a currently valid V8 context. */
    default boolean isHandleValid(long handle) { return true; }

    /** Returns whether the given Java type can be passed to the page as a proxy (annotated with {@link JsAccessible} or registered via {@link JsAccessibleTypes}). */
    default boolean isInjectable(Class<?> type) { return false; }

    /** Releases an object handle asynchronously without waiting for confirmation. */
    void release(long handle);

    /** Registers Promise settlement callbacks and returns the subscription ID; callbacks are invoked on the event thread once settled. */
    long subscribePromise(JsPromiseHandler onFulfilled, JsPromiseHandler onRejected);

    /** Returns whether the current thread is the event thread, where blocking waits are disallowed. */
    boolean isEventThread();

    /** Returns the main frame of the {@code Browser} owning this transport. */
    io.vlinx.webview.frame.Frame mainFrame();

    /** Resolves a {@link io.vlinx.webview.frame.Frame} by its host frame identifier (empty string denotes the main frame). */
    default io.vlinx.webview.frame.Frame frameOf(String frameId) {
        return mainFrame();
    }
}
