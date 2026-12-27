package io.vlinx.webview;

import io.vlinx.webview.event.Observer;
import io.vlinx.webview.event.Subscription;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Thread-safe observer registry with synchronized registration and lock-free dispatch;
 * closing or unsubscribing does not block waiting for in-flight callbacks.
 * <b>Internal use only</b>, shared across feature packages implementing {@code Observable}.
 */
public final class EventSubscriptions<T> {
    private static final DateTimeFormatter LOG_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private final List<Registration<?>> registrations = new ArrayList<>();
    private boolean closed;

    public synchronized <E extends T> Subscription register(Class<E> eventClass, Observer<E> observer) {
        Objects.requireNonNull(eventClass, "eventClass");
        Objects.requireNonNull(observer, "observer");
        for (Registration<?> registration : registrations) {
            if (registration.eventClass == eventClass && registration.observer == observer
                    && !registration.isUnsubscribed()) return registration;
        }
        Registration<E> registration = new Registration<>(eventClass, observer);
        if (closed) registration.unsubscribed.set(true);
        else registrations.add(registration);
        return registration;
    }

    public void dispatch(T event) {
        List<Registration<?>> snapshot;
        synchronized (this) {
            if (closed) return;
            snapshot = List.copyOf(registrations);
        }
        for (Registration<?> registration : snapshot) registration.deliver(event);
    }

    /** Returns {@code true} if at least one active observer would receive events of type {@code eventClass}, allowing callers to skip unused event preparation. */
    public synchronized boolean hasObserverFor(Class<?> eventClass) {
        for (Registration<?> registration : registrations) {
            if (!registration.isUnsubscribed() && registration.eventClass.isAssignableFrom(eventClass)) return true;
        }
        return false;
    }

    public synchronized void close() {
        if (closed) return;
        closed = true;
        for (Registration<?> registration : registrations) registration.unsubscribed.set(true);
        registrations.clear();
    }

    private final class Registration<E extends T> implements Subscription {
        private final Class<E> eventClass;
        private final Observer<E> observer;
        private final AtomicBoolean unsubscribed = new AtomicBoolean();

        Registration(Class<E> eventClass, Observer<E> observer) {
            this.eventClass = eventClass;
            this.observer = observer;
        }

        void deliver(T event) {
            // In-flight notifications concurrent with unsubscribe() may still complete; user callbacks are invoked without holding the registry lock.
            if (unsubscribed.get() || !eventClass.isInstance(event)) return;
            try {
                observer.on(eventClass.cast(event));
            } catch (RuntimeException exception) {
                synchronized (System.err) {
                    System.err.printf("%s [%-5s] [%s] event=%s%n",
                            LocalDateTime.now().format(LOG_TIME), "WARN", "system", "event_observer_failed");
                    exception.printStackTrace(System.err);
                }
            }
        }

        @Override
        public void unsubscribe() {
            unsubscribed.set(true);
            synchronized (EventSubscriptions.this) {
                registrations.remove(this);
            }
        }

        @Override
        public boolean isUnsubscribed() {
            return unsubscribed.get();
        }
    }
}
