package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.browser.event.TitleChanged;
import io.vlinx.webview.event.Observer;
import io.vlinx.webview.event.Subscription;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * event.Observable.on, event.Observer.on and event.Subscription.unsubscribe / isUnsubscribed on real TitleChanged events:
 * delivery, registering the same observer twice, unsubscribing, an observer that throws, and closing the browser.
 */
public final class SubscriptionAcceptance {
    private static int checks;
    private static Browser browser;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static void title(String text) throws InterruptedException {
        browser.mainFrame().orElseThrow().executeJavaScript("document.title = '" + text + "'; 0");
        Thread.sleep(400);
    }

    public static void main(String[] args) throws Exception {
        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable()).url("about:blank").size(300, 200).build());
        browser.navigation().loadUrlAndWait("data:text/html,<title>start</title>");
        List<String> seen = new CopyOnWriteArrayList<>();
        List<String> second = new CopyOnWriteArrayList<>();
        Observer<TitleChanged> observer = event -> seen.add(event.title());
        Subscription subscription = browser.on(TitleChanged.class, observer);
        Subscription again = browser.on(TitleChanged.class, observer);
        browser.on(TitleChanged.class, event -> { throw new IllegalStateException("observer failure"); });
        Subscription other = browser.on(TitleChanged.class, event -> second.add(event.title()));
        try {
            check("a new subscription is not unsubscribed", !subscription.isUnsubscribed() && !other.isUnsubscribed());
            check("registering the same observer for the same type again returns the same subscription", again == subscription);
            title("one");
            System.out.println("OBSERVED " + seen + " / " + second);
            check("Observer.on gets the real event once, even though it was registered twice", seen.equals(List.of("one")));
            check("an observer that throws does not stop the others", second.equals(List.of("one")));

            subscription.unsubscribe();
            check("unsubscribe(): isUnsubscribed() is true", subscription.isUnsubscribed());
            title("two");
            check("after unsubscribe(): no more events for it, others still get them", seen.equals(List.of("one"))
                    && second.equals(List.of("one", "two")));
            subscription.unsubscribe();
            check("unsubscribe() again is harmless", subscription.isUnsubscribed());

            Subscription renewed = browser.on(TitleChanged.class, observer);
            check("registering the observer again after unsubscribing gives a new, live subscription", renewed != subscription
                    && !renewed.isUnsubscribed());
            title("three");
            check("the renewed subscription receives events", seen.equals(List.of("one", "three")));
        } finally {
            browser.close();
        }
        check("closing the browser ends every subscription", other.isUnsubscribed());
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
