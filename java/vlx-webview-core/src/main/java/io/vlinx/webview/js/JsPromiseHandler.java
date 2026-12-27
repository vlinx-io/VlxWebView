package io.vlinx.webview.js;

/**
 * Java callback handler for a {@link JsPromise}, invoked on the Browser event executor.
 * For {@code then}/{@code catch}, the first argument is the fulfillment value or rejection reason;
 * {@code finally} receives no arguments. The return value resolves the derived Promise, and any
 * thrown exception rejects it; returning a {@link JsPromise} or {@link java.util.concurrent.CompletionStage}
 * is supported.
 */
@FunctionalInterface
public interface JsPromiseHandler {
    Object invoke(Object... arguments);
}
