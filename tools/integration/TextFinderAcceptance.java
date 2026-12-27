package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.ObjectClosedException;
import io.vlinx.webview.search.FindOptions;
import io.vlinx.webview.search.FindResult;
import io.vlinx.webview.search.TextFinder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/** TextFinder / FindOptions / FindResult on a real page. */
public final class TextFinderAcceptance {
    private static int checks;
    private static Browser browser;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean throwsType(Class<? extends Throwable> type, Runnable action) {
        try { action.run(); return false; }
        catch (RuntimeException e) { return type.isInstance(e); }
    }

    /** find(text, options, consumer) and wait for the final (not searching) result delivered to the consumer. */
    private static FindResult findAndWait(TextFinder finder, String text, FindOptions options, List<FindResult> seen) throws Exception {
        CompletableFuture<FindResult> last = new CompletableFuture<>();
        finder.find(text, options, r -> {
            seen.add(r);
            if (!r.isSearching()) last.complete(r);
        });
        return last.get(10, TimeUnit.SECONDS);
    }

    private static String selection() throws Exception {
        return String.valueOf(browser.executeJavaScript("getSelection().toString()").get(5, TimeUnit.SECONDS));
    }

    public static void main(String[] args) throws Exception {
        FindOptions.Builder builder = FindOptions.newBuilder();
        check("FindOptions builder setters return it", builder.matchCase(true) == builder && builder.searchBackward(true) == builder);
        FindOptions options = builder.build();
        check("FindOptions getters", options.isMatchCase() && options.isSearchBackward());
        FindOptions plain = FindOptions.newBuilder().build();
        check("FindOptions defaults", !plain.isMatchCase() && !plain.isSearchBackward());

        Path page = Files.createDirectories(Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-text-finder"))
                .resolve("page.html");
        Files.writeString(page, "<!doctype html><meta charset=utf-8><body style=\"font-size:20px\">"
                + "<p>apple one</p><p>banana Apple two</p><p>apple three</p><p>APPLE four</p></body>");
        CompletableFuture<Void> loaded = new CompletableFuture<>();
        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url(page.toUri().toString()).size(500, 400)
                .listener(event -> { if (event instanceof BrowserEvent.LoadFinished) loaded.complete(null); })
                .build());
        TextFinder finder = browser.textFinder();
        try {
            loaded.get(30, TimeUnit.SECONDS);
            check("textFinder().browser() is the browser", finder.browser() == browser);

            CompletableFuture<FindResult> viaConsumer = new CompletableFuture<>();
            List<FindResult> seen = new CopyOnWriteArrayList<>();
            finder.find("apple", r -> { seen.add(r); if (!r.isSearching()) viaConsumer.complete(r); });
            FindResult first = viaConsumer.get(10, TimeUnit.SECONDS);
            System.out.println("OBSERVED results " + seen);
            check("find(text, consumer) delivers a final result", !first.isSearching());
            check("numberOfMatches counts case-insensitive matches", first.numberOfMatches() == 4);
            check("selectedMatch is the index of the first match", first.selectedMatch() == 0);
            FindResult second = findAndWait(finder, "apple", FindOptions.newBuilder().build(), seen);
            check("same text again selects the next match", second.selectedMatch() == 1 && second.numberOfMatches() == 4);

            FindResult exact = findAndWait(finder, "APPLE", FindOptions.newBuilder().matchCase(true).build(), seen);
            check("matchCase limits matches", exact.numberOfMatches() == 1 && exact.selectedMatch() == 0);
            finder.stopFindingAndClearSelection();
            Thread.sleep(300);
            FindResult back = findAndWait(finder, "apple", FindOptions.newBuilder().searchBackward(true).build(), seen);
            System.out.println("OBSERVED backward " + back);
            check("searchBackward starts from the last match", back.numberOfMatches() == 4 && back.selectedMatch() == 3);

            FindResult none = findAndWait(finder, "zzzz", FindOptions.newBuilder().build(), seen);
            check("no matches: numberOfMatches and selectedMatch are -1", none.numberOfMatches() == -1 && none.selectedMatch() == -1
                    && none.isEmpty());

            findAndWait(finder, "banana", FindOptions.newBuilder().build(), seen);
            finder.stopFindingAndKeepSelection();
            Thread.sleep(300);
            check("stopFindingAndKeepSelection keeps the selected match", "banana".equals(selection()));
            findAndWait(finder, "three", FindOptions.newBuilder().build(), seen);
            finder.stopFindingAndClearSelection();
            Thread.sleep(300);
            check("stopFindingAndClearSelection clears it", selection().isEmpty());

            check("blank text IAE", throwsType(IllegalArgumentException.class, () -> finder.find(" ", r -> { }))
                    && throwsType(IllegalArgumentException.class, () -> finder.find("", r -> { })));
        } finally {
            browser.close();
        }
        check("closed browser -> ObjectClosedException", throwsType(ObjectClosedException.class, () -> finder.find("apple", r -> { })));
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
