package io.vlinx.webview.js;

import java.util.concurrent.CompletableFuture;

/**
 * Handle to a live JavaScript {@code Function} inside a page. Distinct from
 * {@link io.vlinx.webview.JsFunction}, which exposes a Java callback to JavaScript.
 */
public class JsFunction extends JsObject {

    JsFunction(JsTransport transport, long id, String typeName, String json) {
        super(transport, id, typeName, json);
    }

    /**
     * Invokes this JavaScript function synchronously.
     *
     * @param thisObject the {@code this} receiver passed to the function, or {@code null}
     */
    @SuppressWarnings("unchecked")
    public <T> T invoke(JsObject thisObject, Object... args) {
        Object[] all = new Object[args.length + 1];
        all[0] = thisObject;
        System.arraycopy(args, 0, all, 1, args.length);
        return (T) await(op(JsObjects.OP_INVOKE, "", all));
    }

    /**
     * Invokes this JavaScript function asynchronously without blocking. Immediately throws if an
     * argument type is unsupported or if the function or any argument handle is already closed;
     * completes exceptionally with {@link io.vlinx.webview.JsException} if the JS function throws;
     * cancels the returned future if the browser closes or navigates while execution is in flight.
     */
    @SuppressWarnings("unchecked")
    public <T> CompletableFuture<T> invokeAsync(JsObject thisObject, Object... args) {
        Object[] all = new Object[args.length + 1];
        all[0] = thisObject;
        System.arraycopy(args, 0, all, 1, args.length);
        CompletableFuture<Object> raw = opAsync(JsObjects.OP_INVOKE, "", all);
        if (raw.isCompletedExceptionally()) {
            try {
                raw.join();
            } catch (java.util.concurrent.CompletionException e) {
                if (e.getCause() instanceof RuntimeException runtime) throw runtime;
                throw e;
            }
        }
        CompletableFuture<T> result = new io.vlinx.webview.protocol.UiAwareFuture<>();
        raw.whenComplete((value, error) -> {
            if (error == null) {
                result.complete((T) value);
            } else if (!transport.isHandleValid(id())) {
                // Browser closed or page navigated away: cancel the future instead of surfacing a transport error.
                result.cancel(false);
            } else {
                Throwable cause = error instanceof java.util.concurrent.CompletionException && error.getCause() != null
                        ? error.getCause() : error;
                result.completeExceptionally(cause);
            }
        });
        return result;
    }
}
