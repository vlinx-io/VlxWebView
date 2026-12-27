package io.vlinx.webview.event;

/**
 * A receiver of events. Single-method functional interface that can be written as a lambda.
 *
 * <p>Callbacks run on the Browser's event thread; avoid long-running or blocking work inside
 * an observer because that thread also dispatches load events and completes pending requests.
 */
@FunctionalInterface
public interface Observer<T> {

    void on(T event);
}
