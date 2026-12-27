package io.vlinx.webview.callback;

import java.util.concurrent.CompletableFuture;

/** Registration handle for a default UI handler. Closing it unregisters the owner's handler and cancels its pending requests. */
public interface HandlerRegistration extends AutoCloseable {
    /** Completes when the host confirms the current handler configuration; completes exceptionally if configuration fails. */
    CompletableFuture<Void> ready();

    @Override
    void close();
}
