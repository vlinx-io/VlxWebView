package io.vlinx.webview.js;

import io.vlinx.webview.JsException;
import java.util.Objects;

/**
 * Represents a JavaScript {@code Promise} in a page. The return value of a Java handler determines
 * the resolution of the derived Promise, while an uncaught exception rejects it. Returning a page
 * Promise follows standard Promise assimilation rules. Handlers run on the Browser event executor.
 */
public class JsPromise extends JsObject {

    JsPromise(JsTransport transport, long id, String typeName, String json) {
        super(transport, id, typeName, json);
    }

    public JsPromise then(JsPromiseHandler onFulfilled, JsPromiseHandler onRejected) {
        return chain(onFulfilled, onRejected, "then");
    }

    public JsPromise then(JsPromiseHandler onFulfilled) {
        return then(Objects.requireNonNull(onFulfilled, "onFulfilled"), null);
    }

    public JsPromise catchError(JsPromiseHandler onRejected) {
        return then(null, Objects.requireNonNull(onRejected, "onRejected"));
    }

    /** Argument-less cleanup handler. Normal completion preserves the original settlement; throwing or returning a rejected Promise overrides it. */
    public JsPromise finallyExecute(JsPromiseHandler handler) {
        return chain(Objects.requireNonNull(handler, "handler"), null, "finally");
    }

    private JsPromise chain(JsPromiseHandler fulfilled, JsPromiseHandler rejected, String method) {
        long subscription = transport.subscribePromise(fulfilled, rejected);
        try {
            int mask = (fulfilled == null ? 0 : 1) | (rejected == null ? 0 : 2);
            Object derived = await(op(JsObjects.OP_PROMISE_CHAIN, "", String.valueOf(subscription), mask, method));
            if (!(derived instanceof JsPromise promise)) {
                throw new JsException("Host did not return a derived Promise");
            }
            return promise;
        } catch (RuntimeException error) {
            transport.unsubscribePromise(subscription);
            throw error;
        }
    }
}
