package io.vlinx.webview;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

/** Internal registry for browser closing notifications; dispatches asynchronously without blocking on UI or app callbacks. */
final class ClosingListeners {
    private static final DateTimeFormatter LOG_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private final Executor executor;
    private final Set<Registration> registrations = new HashSet<>();
    private boolean started;

    ClosingListeners(Executor executor) {
        this.executor = Objects.requireNonNull(executor);
    }

    AutoCloseable register(Runnable callback) {
        Registration registration = new Registration(Objects.requireNonNull(callback));
        boolean dispatch;
        synchronized (this) {
            dispatch = started;
            if (!dispatch) registrations.add(registration);
        }
        if (dispatch) registration.dispatch();
        return registration;
    }

    void begin() {
        ArrayList<Registration> pending;
        synchronized (this) {
            if (started) return;
            started = true;
            pending = new ArrayList<>(registrations);
            registrations.clear();
        }
        pending.forEach(Registration::dispatch);
    }

    private final class Registration implements AutoCloseable {
        // At most one of close() or dispatch execution can transition pending from true to false.
        private final AtomicBoolean pending = new AtomicBoolean(true);
        private final Runnable callback;

        Registration(Runnable callback) {
            this.callback = callback;
        }

        void dispatch() {
            executor.execute(() -> {
                if (!pending.compareAndSet(true, false)) return;
                try {
                    callback.run();
                } catch (RuntimeException exception) {
                    synchronized (System.err) {
                        System.err.printf("%s [%-5s] [%s] event=%s%n",
                                LocalDateTime.now().format(LOG_TIME), "WARN", "system", "closing_callback_failed");
                        exception.printStackTrace(System.err);
                    }
                }
            });
        }

        @Override
        public void close() {
            pending.compareAndSet(true, false);
            synchronized (ClosingListeners.this) {
                registrations.remove(this);
            }
        }
    }
}
