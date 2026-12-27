package io.vlinx.webview.print;

import io.vlinx.webview.event.Observer;
import io.vlinx.webview.event.Subscription;
import io.vlinx.webview.print.event.PrintJobEvent;

/** Implementation of {@link PrintJob}: holds the settings instance and event subscription registry. */
final class PrintJobImpl<S extends PrintSettings> implements PrintJob<S> {
    private final S settings;
    private final io.vlinx.webview.EventSubscriptions<PrintJobEvent> subscriptions = new io.vlinx.webview.EventSubscriptions<>();

    PrintJobImpl(S settings) {
        this.settings = settings;
    }

    @Override
    public S settings() {
        return settings;
    }

    @Override
    public <E extends PrintJobEvent> Subscription on(Class<E> eventClass, Observer<E> observer) {
        return subscriptions.register(eventClass, observer);
    }

    void completed(boolean success) {
        subscriptions.dispatch((io.vlinx.webview.print.event.PrintCompleted) () -> success);
    }

    void pageCount(int count) {
        subscriptions.dispatch((io.vlinx.webview.print.event.PageCountUpdated) () -> count);
    }
}
