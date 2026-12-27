package io.vlinx.webview.dom.event;

import io.vlinx.webview.event.Observer;

import java.util.List;

/**
 * A DOM object capable of receiving events and registering event listeners. Implemented by
 * {@link io.vlinx.webview.dom.Node}.
 *
 * <p>Listeners run on the {@code Browser} callback executor thread, where synchronous DOM methods
 * may be called safely without deadlocking.
 *
 * <p>{@link #dispatch(Event)} dispatches a Java-created synthetic event into the page. Note that
 * synthetic DOM events differ from real user input: page listeners run, but untrusted synthetic
 * events do not trigger browser-level default user actions such as navigating links on synthetic
 * clicks or inserting text into inputs on synthetic {@code keydown} events. Use
 * {@code browser.sendMousePress*} / {@code browser.sendKey*} to simulate real user input.
 */
public interface EventTarget {

    /**
     * Registers an event listener on this target.
     *
     * @param useCapture {@code true} to listen during the capturing phase (root down to target),
     *                   {@code false} to listen during the bubbling phase
     */
    void addEventListener(EventType eventType, Observer<Event> listener, boolean useCapture);

    /**
     * Registers an event listener with explicit {@link EventOptions} (such as synchronous
     * {@code preventDefault} or {@code stopPropagation} in the renderer).
     *
     * <p>See {@link EventOptions} for why default-action cancellation is declared at registration
     * time rather than inside the Java callback.
     */
    void addEventListener(EventType eventType, Observer<Event> listener, EventOptions options);

    /** Removes a previously registered listener matching {@code eventType}, {@code listener}, and {@code useCapture}. */
    void removeEventListener(EventType eventType, Observer<Event> listener, boolean useCapture);

    /** Returns the listeners currently registered on this target for the given event type and phase. */
    List<Observer<Event>> eventListeners(EventType eventType, boolean useCapture);

    /**
     * Dispatches a Java-created synthetic event onto this target. Construct events using the
     * {@link io.vlinx.webview.dom.Document#createEvent} family of methods.
     *
     * <p>Dispatch is synchronous: all matching page listeners have completed by the time this
     * method returns.
     *
     * @return {@code true} if no listener called {@code preventDefault()}, or {@code false} if the
     *         event was cancelled, matching standard DOM {@code EventTarget.dispatchEvent}
     * @throws io.vlinx.webview.dom.DomException if {@code event} was not created via
     *                                           {@code Document.createEvent*} (events received from
     *                                           the page cannot be re-dispatched)
     */
    boolean dispatch(Event event);
}
