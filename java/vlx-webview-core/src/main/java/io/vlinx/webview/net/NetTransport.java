package io.vlinx.webview.net;

import io.vlinx.webview.protocol.Message;

import java.util.concurrent.CompletableFuture;

/**
 * Transport channel between the {@code net} package and the native host. Implemented by
 * {@link io.vlinx.webview.Browser} so classes in {@code net} depend only on this interface rather
 * than directly on {@code Browser}.
 */
public interface NetTransport {

    /** Sends a control message; the returned future completes when the matching response (OK, ERROR, or result payload) arrives. */
    CompletableFuture<Message> send(int type, byte[] body);

    /** Returns {@code true} if the current thread is the control channel reader thread, where blocking synchronously would deadlock. */
    default boolean isReaderThread() {
        return false;
    }
}
