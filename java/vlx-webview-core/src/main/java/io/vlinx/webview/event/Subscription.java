package io.vlinx.webview.event;

/** Registration handle for an event observer; unsubscribing is idempotent and allows in-flight callbacks to finish. */
public interface Subscription {
    /** Stops receiving subsequent event notifications. */
    void unsubscribe();

    /** Returns {@code true} if explicitly unsubscribed or if the owning event source has been closed. */
    boolean isUnsubscribed();
}
