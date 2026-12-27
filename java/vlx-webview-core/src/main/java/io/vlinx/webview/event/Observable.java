package io.vlinx.webview.event;

/** An event source that supports registering observers by event type. */
public interface Observable<T> {
    /**
     * Subscribes to events of the specified type and its subtypes. Registering the same
     * event type and observer instance again returns the existing active subscription.
     * If the event source is already closed, returns an already-unsubscribed subscription.
     */
    <E extends T> Subscription on(Class<E> eventClass, Observer<E> observer);
}
