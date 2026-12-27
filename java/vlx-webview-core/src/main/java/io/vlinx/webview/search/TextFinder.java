package io.vlinx.webview.search;

import io.vlinx.webview.protocol.BodyWriter;
import io.vlinx.webview.protocol.HostChannel;
import io.vlinx.webview.protocol.Message;
import io.vlinx.webview.protocol.MessageType;
import io.vlinx.webview.ui.Rect;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * In-page text search service obtained from {@code browser.textFinder()}. Corresponds to
 * JxBrowser's {@code com.teamdev.jxbrowser.search.TextFinder}.
 *
 * <pre>{@code
 * FindResult result = browser.textFinder().find("search term").join();
 * System.out.println("Matches: " + result.numberOfMatches());
 * browser.textFinder().find("search term").join();   // Call again to jump to the next match
 * browser.textFinder().stopFindingAndClearSelection().join();
 * }</pre>
 *
 * <h2>Repeated Calls Advance to the Next Match</h2>
 *
 * <p>Calling {@link #find} repeatedly with the same query and options advances to the next match,
 * just like pressing Enter in a browser find bar. Changing the query or case-sensitivity restarts
 * the search from the beginning; the host tracks the previous query to determine continuation.
 *
 * <h2>Future Completion Semantics</h2>
 *
 * <p>The returned future completes when the <b>final</b> update arrives (where
 * {@link FindResult#searching()} is {@code false}) and the match count is definitive. To observe
 * intermediate incremental updates, use an overload accepting a {@link Consumer}.
 */
public final class TextFinder {

    private final HostChannel channel;
    private volatile io.vlinx.webview.Browser browser;
    /** Currently active search awaiting completion; at most one search is active at a time, and a newer search supersedes an older one. */
    private final AtomicReference<Pending> pending = new AtomicReference<>();

    public TextFinder(HostChannel channel) {
        this.channel = channel;
    }

    /** Associates the owning {@code Browser}. <b>For internal use</b> after {@code Browser} construction. */
    public void attachBrowser(io.vlinx.webview.Browser browser) {
        this.browser = browser;
    }

    /** Returns the owning browser. */
    public io.vlinx.webview.Browser browser() {
        return browser;
    }

    /**
     * Searches for {@code text} (case-insensitive, forward) and forwards every update to
     * {@code consumer}; calling again with the same text advances to the next match. Matches
     * JxBrowser's signature.
     */
    public void find(String text, Consumer<FindResult> consumer) {
        find(text, FindOptions.defaults(), java.util.Objects.requireNonNull(consumer, "consumer"));
    }

    /** Searches for {@code text} using default options (case-insensitive, forward). */
    public CompletableFuture<FindResult> find(String text) {
        return find(text, FindOptions.defaults(), null);
    }

    public CompletableFuture<FindResult> find(String text, FindOptions options) {
        return find(text, options, null);
    }

    /**
     * Searches for {@code text}, delivering intermediate and final updates to {@code onUpdate}.
     *
     * @param onUpdate optional callback invoked on the browser instance's event thread (may be {@code null})
     */
    public CompletableFuture<FindResult> find(String text, FindOptions options,
                                              Consumer<FindResult> onUpdate) {
        java.util.Objects.requireNonNull(text, "text");
        if (text.isBlank()) {
            throw new IllegalArgumentException("Search text cannot be empty or blank; use stopFinding to stop searching");
        }
        if (browser != null && !browser.isAlive()) {
            throw new io.vlinx.webview.ObjectClosedException("Browser is already closed");
        }
        CompletableFuture<FindResult> result = new io.vlinx.webview.protocol.UiAwareFuture<>();
        Pending previous = pending.getAndSet(new Pending(result, onUpdate));
        if (previous != null) {
            // Complete the superseded search exceptionally so callers never hang awaiting a final update.
            previous.future.completeExceptionally(
                    new IllegalStateException("Find operation was superseded by a newer find request"));
        }
        byte[] body = new BodyWriter()
                .string(text)
                .u8(options.searchBackward() ? 0 : 1)
                .u8(options.matchCase() ? 1 : 0)
                .u8(1)   // Repeating the same query advances to the next match (determined on the host)
                .toBytes();
        channel.send(MessageType.FIND, body).whenComplete((response, error) -> {
            if (error != null) {
                failPending(error);
            } else if (response.type() == MessageType.ERROR) {
                failPending(new IOException("Host error: " + response.reader().string()));
            }
        });
        return result;
    }

    /** Stops searching while keeping the currently highlighted selection on the page. */
    public CompletableFuture<Void> stopFindingAndKeepSelection() {
        return stopFinding(false);
    }

    /** Stops searching and clears all match highlights and selection. */
    public CompletableFuture<Void> stopFindingAndClearSelection() {
        return stopFinding(true);
    }

    private CompletableFuture<Void> stopFinding(boolean clearSelection) {
        Pending current = pending.getAndSet(null);
        if (current != null) {
            // Stopped explicitly: complete any waiting future normally with the last known state (searching = false).
            FindResult last = current.last;
            current.future.complete(last == null ? FindResult.fromEngine(0, 0, false, Rect.empty())
                    : new FindResult(last.selectedMatch(), last.numberOfMatches(), false, last.selection()));
        }
        return channel.send(MessageType.FIND_STOP, new BodyWriter().u8(clearSelection ? 1 : 0).toBytes())
                .thenAccept(response -> {
                    if (response.type() == MessageType.ERROR) {
                        throw new CompletionException(
                                new IOException("Host error: " + response.reader().string()));
                    }
                });
    }

    /** Handles a {@code FIND_RESULT} event pushed by the host. <b>For internal use</b> by {@code Browser}. */
    public void onEvent(Message message) {
        var reader = message.reader();
        reader.i32();                       // CEF find identifier, not exposed at this layer
        int count = reader.i32();
        int active = reader.i32();
        boolean finalUpdate = reader.u8() != 0;
        Rect selection = Rect.of(reader.i32(), reader.i32(), reader.i32(), reader.i32());
        FindResult result = FindResult.fromEngine(active, count, !finalUpdate, selection);

        Pending current = pending.get();
        if (current == null) {
            return;
        }
        current.last = result;
        if (current.onUpdate != null) {
            current.onUpdate.accept(result);
        }
        if (finalUpdate && pending.compareAndSet(current, null)) {
            current.future.complete(result);
        }
    }

    private void failPending(Throwable error) {
        Pending current = pending.getAndSet(null);
        if (current != null) {
            current.future.completeExceptionally(error);
        }
    }

    private static final class Pending {
        final CompletableFuture<FindResult> future;
        final Consumer<FindResult> onUpdate;
        volatile FindResult last;

        Pending(CompletableFuture<FindResult> future, Consumer<FindResult> onUpdate) {
            this.future = future;
            this.onUpdate = onUpdate;
        }
    }
}
