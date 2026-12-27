package io.vlinx.webview.dom;

import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;

/**
 * Internal transport bridge between the DOM package and the native host. <b>Internal API; callers
 * do not need to interact with this interface</b>; obtain a {@code Frame} from
 * {@code browser.mainFrame()} and access its {@code Document} instead.
 *
 * <p>Implemented by {@code Browser}. Extracting this interface keeps the {@code dom} package
 * decoupled from {@code Browser} internals: {@code dom} handles wire encoding and the object
 * model, while {@code Browser} handles message transport.
 */
public interface DomTransport {

    /**
     * Sends an encoded DOM request and blocks until the response arrives.
     *
     * <p>Implementations must throw {@link DomThreadException} immediately if invoked on the
     * control channel's reader thread rather than deadlocking, and must time out rather than
     * blocking indefinitely.
     *
     * @param body encoded request payload
     * @return encoded response payload
     */
    byte[] call(byte[] body);

    /** Releases a batch of node handles asynchronously (fire-and-forget). */
    void release(byte[] body);

    /** Executes synchronous DOM code on the dedicated DOM worker thread (never the reader thread). */
    <T> CompletableFuture<T> async(Callable<T> task);

    /** Invokes a DevTools protocol method and returns its JSON response, or throws if unavailable. */
    default String devTools(String method, String paramsJson) {
        throw new UnsupportedOperationException("DevTools is not available here");
    }
}
