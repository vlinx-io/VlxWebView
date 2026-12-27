package io.vlinx.webview;

import io.vlinx.webview.event.Observer;
import io.vlinx.webview.event.Subscription;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Pure-Java event subscription registry contract regression; does not launch CEF and does not prove Browser event-thread or global lifecycle behavior. */
public final class EventSubscriptionAcceptance {
    private static int passed;

    private static void check(String label, boolean success) {
        if (!success) throw new AssertionError(label);
        passed++;
        System.out.println("PASS " + label);
    }

    private static void requireNullRejection(Runnable action, String label) {
        try {
            action.run();
            throw new AssertionError(label);
        } catch (NullPointerException expected) {
            check(label, true);
        }
    }

    public static void main(String[] args) throws Exception {
        EventSubscriptions<BrowserEvent> events = new EventSubscriptions<>();
        AtomicInteger titles = new AtomicInteger();
        Observer<BrowserEvent.TitleChanged> titleObserver = event -> titles.incrementAndGet();
        Subscription title = events.register(BrowserEvent.TitleChanged.class, titleObserver);
        check("new registration is active", !title.isUnsubscribed());
        check("duplicate registration returns existing subscription", title == events.register(BrowserEvent.TitleChanged.class, titleObserver));
        events.dispatch(new BrowserEvent.LoadStarted("Synthetic"));
        check("only matching event types are notified", titles.get() == 0);
        events.dispatch(new BrowserEvent.TitleChanged("Synthetic"));
        check("duplicate registration notifies only once", titles.get() == 1);

        AtomicInteger all = new AtomicInteger();
        Subscription allEvents = events.register(BrowserEvent.class, event -> all.incrementAndGet());
        events.dispatch(new BrowserEvent.TitleChanged("Synthetic"));
        check("supertype receives subtype events", all.get() == 1 && titles.get() == 2);
        title.unsubscribe();
        title.unsubscribe();
        check("unsubscribe is idempotent and status is queryable", title.isUnsubscribed());
        events.dispatch(new BrowserEvent.TitleChanged("Synthetic"));
        check("unsubscribe stops subsequent notifications without affecting other observers", titles.get() == 2 && all.get() == 2);
        Subscription replacement = events.register(BrowserEvent.TitleChanged.class, titleObserver);
        check("re-registering after unsubscribe creates a new active subscription", replacement != title && !replacement.isUnsubscribed());
        events.dispatch(new BrowserEvent.TitleChanged("Synthetic"));
        check("re-registration resumes notifications", titles.get() == 3);

        EventSubscriptions<BrowserEvent> exceptional = new EventSubscriptions<>();
        exceptional.register(BrowserEvent.class, event -> { throw new IllegalStateException("Synthetic observer failure"); });
        AtomicInteger afterException = new AtomicInteger();
        exceptional.register(BrowserEvent.class, event -> afterException.incrementAndGet());
        exceptional.dispatch(new BrowserEvent.BrowserCreated());
        check("observer exception does not block other registrations", afterException.get() == 1);

        EventSubscriptions<BrowserEvent> changing = new EventSubscriptions<>();
        AtomicInteger selfCount = new AtomicInteger();
        Subscription[] self = new Subscription[1];
        self[0] = changing.register(BrowserEvent.class, event -> {
            selfCount.incrementAndGet();
            self[0].unsubscribe();
        });
        changing.dispatch(new BrowserEvent.BrowserCreated());
        changing.dispatch(new BrowserEvent.BrowserCreated());
        check("callback can unsubscribe itself without deadlock", selfCount.get() == 1 && self[0].isUnsubscribed());

        Subscription[] later = new Subscription[1];
        AtomicInteger laterCount = new AtomicInteger();
        changing.register(BrowserEvent.class, event -> later[0].unsubscribe());
        later[0] = changing.register(BrowserEvent.class, event -> laterCount.incrementAndGet());
        changing.dispatch(new BrowserEvent.BrowserCreated());
        check("unsubscribing an unnotified registration during dispatch takes effect immediately", laterCount.get() == 0);

        EventSubscriptions<BrowserEvent> concurrent = new EventSubscriptions<>();
        CountDownLatch go = new CountDownLatch(1);
        List<Subscription> results = java.util.Collections.synchronizedList(new ArrayList<>());
        Observer<BrowserEvent> sharedObserver = event -> { };
        List<Thread> registrars = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            Thread thread = new Thread(() -> {
                try {
                    if (!go.await(2, TimeUnit.SECONDS)) throw new AssertionError("register start timed out");
                    results.add(concurrent.register(BrowserEvent.class, sharedObserver));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }, "subscription-registrar-" + i);
            registrars.add(thread);
            thread.start();
        }
        go.countDown();
        for (Thread thread : registrars) thread.join(3000);
        check("all concurrent registration threads finished", registrars.stream().noneMatch(Thread::isAlive));
        check("concurrent duplicate registrations create only one active subscription", results.size() == 16
                && results.stream().allMatch(result -> result == results.get(0)));

        EventSubscriptions<BrowserEvent> inFlight = new EventSubscriptions<>();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger inFlightCount = new AtomicInteger();
        Subscription running = inFlight.register(BrowserEvent.class, event -> {
            inFlightCount.incrementAndGet();
            entered.countDown();
            try {
                if (!release.await(3, TimeUnit.SECONDS)) throw new AssertionError("callback release timed out");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        var dispatchFailure = new java.util.concurrent.atomic.AtomicReference<Throwable>();
        Thread dispatcher = new Thread(() -> {
            try {
                inFlight.dispatch(new BrowserEvent.BrowserCreated());
            } catch (Throwable failure) {
                dispatchFailure.set(failure);
            }
        }, "subscription-dispatcher");
        dispatcher.start();
        try {
            check("controlled callback has started", entered.await(2, TimeUnit.SECONDS));
            running.unsubscribe();
            check("unsubscribe does not wait for in-flight callback and updates state immediately", running.isUnsubscribed() && dispatcher.isAlive());
            inFlight.dispatch(new BrowserEvent.BrowserCreated());
            check("unsubscribing during in-flight callback prevents new notifications", inFlightCount.get() == 1);
        } finally {
            release.countDown();
            dispatcher.join(3000);
        }
        check("in-flight callback and thread terminate in bounded time", !dispatcher.isAlive() && dispatchFailure.get() == null);

        events.close();
        events.close();
        check("closing event source unsubscribes all registrations", replacement.isUnsubscribed() && allEvents.isUnsubscribed());
        int beforeCloseNotification = all.get();
        events.dispatch(new BrowserEvent.BrowserCreated());
        check("no events are dispatched after close", all.get() == beforeCloseNotification);
        check("new registration after close is already unsubscribed", events.register(BrowserEvent.class, event -> { }).isUnsubscribed());
        requireNullRejection(() -> events.register(null, sharedObserver), "null event type rejected");
        requireNullRejection(() -> events.register(BrowserEvent.class, null), "null observer rejected");
        concurrent.close();
        check("single subscription from concurrent duplicate registrations closes with owner", results.get(0).isUnsubscribed());
        exceptional.close();
        changing.close();
        inFlight.close();
        System.out.printf("RESULT %d PASS / 0 FAIL%n", passed);
    }
}
