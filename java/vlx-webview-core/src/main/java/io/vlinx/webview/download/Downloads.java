package io.vlinx.webview.download;

import io.vlinx.webview.protocol.BodyWriter;
import io.vlinx.webview.protocol.HostChannel;
import io.vlinx.webview.protocol.Message;
import io.vlinx.webview.protocol.MessageType;

import java.io.IOException;
import io.vlinx.webview.callback.AsyncHandlers;
import io.vlinx.webview.callback.HandlerRegistration;
import java.time.Duration;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Entry point for managing downloads, obtained via {@code browser.downloads()}. Corresponds to
 * JxBrowser's {@code com.teamdev.jxbrowser.download.Downloads} together with its
 * {@code StartDownloadCallback}.
 *
 * <pre>{@code
 * browser.downloads().setHandler(download ->
 *         DownloadDecision.saveTo(Path.of("/tmp", download.target().suggestedFileName())))
 *     .join();
 * browser.downloads().addObserver(event -> {
 *     if (event instanceof DownloadEvent.Finished finished) {
 *         System.out.println("Download finished: " + finished.download().fullPath());
 *     }
 * });
 * }</pre>
 *
 * <h2>Downloads require a registered handler</h2>
 *
 * <p><b>You must configure a handler via {@link #setHandler} first</b>; otherwise no download will
 * start and no events will be emitted. This follows the engine's Alloy-style off-screen rendering
 * behavior: without a client handler taking ownership, downloads are canceled by default because
 * there is no built-in download bar or file-save prompt.
 */
public final class Downloads implements AutoCloseable, io.vlinx.webview.profile.ProfileService {

    /** Owning profile; see {@link io.vlinx.webview.profile.ProfileService}. */
    private volatile io.vlinx.webview.profile.Profile owningProfile;

    @Override
    public io.vlinx.webview.profile.Profile profile() {
        return owningProfile;
    }

    /** Sets the owning profile. <b>Internal use only</b>. */
    public void profile(io.vlinx.webview.profile.Profile profile) {
        this.owningProfile = profile;
    }


    private final HostChannel channel;
    private final Map<Long, Download> downloads = new ConcurrentHashMap<>();
    private final List<Download> order = new CopyOnWriteArrayList<>();
    private final List<Consumer<DownloadEvent>> observers = new CopyOnWriteArrayList<>();
    private volatile DownloadHandler handler;
    private final AsyncHandlers<Download, DownloadDecision> handlers;

    private volatile java.util.function.Function<String, io.vlinx.webview.frame.Frame> frameResolver;

    /** Resolves the initiating {@code Frame} from the download's original URL (main frame if same-origin). <b>Internal use only</b>, wired after {@code Browser} creation. */
    public void frameResolver(java.util.function.Function<String, io.vlinx.webview.frame.Frame> resolver) {
        this.frameResolver = resolver;
    }

    private volatile java.util.function.BooleanSupplier readerThread = () -> false;

    /** Sets the predicate checking whether the current thread is the control channel reader thread so synchronous calls reject blocking on it. <b>Internal use only</b>, wired after {@code Browser} creation. */
    public void readerThread(java.util.function.BooleanSupplier check) {
        this.readerThread = check;
    }

    /**
     * Per-request handler router layer (for JxBrowser-shaped {@code StartDownloadCallback}):
     * lower precedence than an explicit handler, higher than default handlers.
     * <b>Internal use only</b>, updated by {@code Browser} when callbacks change.
     */
    public CompletableFuture<Void> setRouter(Function<Download, Function<Download, ? extends CompletionStage<DownloadDecision>>> router,
                                             boolean active) {
        return handlers.setRouter(router, active);
    }

    public Downloads(HostChannel channel) {
        this.channel = channel;
        this.handlers = new AsyncHandlers<>(enabled -> channel.send(MessageType.DOWNLOAD_CONFIG,
                new BodyWriter().u8(enabled ? 1 : 0).toBytes()).thenAccept(response -> {
                    if (response.type() == MessageType.ERROR) throw new CompletionException(
                            new IOException("Failed to configure host callback: " + response.reader().string()));
                }), DownloadDecision.cancel());
    }

    /**
     * Sets the download handler queried before each download starts to choose its destination.
     *
     * <p><b>Replaces any existing handler</b>; passing {@code null} removes the handler and
     * prevents subsequent downloads from starting.
     */
    public CompletableFuture<Void> setHandler(DownloadHandler handler) {
        this.handler = handler;
        return handlers.setHandler(handler == null ? null : request ->
                CompletableFuture.completedFuture(handler.onStart(request)));
    }

    /** Asynchronous handler responsible only for scheduling; must not block the Browser event thread waiting for UI results. */
    public CompletableFuture<Void> setAsyncHandler(Function<Download, ? extends CompletionStage<DownloadDecision>> handler) {
        this.handler = null;
        return handlers.setHandler(handler);
    }

    /** Explicit application handlers take precedence; closing the registration cancels owned in-flight requests and restores the previous default handler. */
    public HandlerRegistration registerDefaultHandler(Object owner,
            Function<Download, ? extends CompletionStage<DownloadDecision>> handler) {
        return handlers.register(owner, handler);
    }

    public void setHandlerTimeout(Duration timeout) { handlers.setTimeout(timeout); }
    public void invalidateRequest(long id) { handlers.invalidate(id); }
    @Override public void close() { handlers.close(); }

    public DownloadHandler handler() {
        return handler;
    }

    /**
     * Returns all downloads started on this instance in chronological order. Corresponds to
     * JxBrowser's {@code Downloads.list()}.
     *
     * <p><b>Session-scoped only.</b> Unlike JxBrowser's profile-backed persistent download history,
     * this list is kept in memory for the lifetime of the current instance.
     *
     * <p>Downloads immediately rejected by the handler with {@link DownloadDecision#cancel()} are
     * <b>excluded</b> because they never started. Downloads canceled after starting remain in the
     * list with state {@link DownloadState#CANCELLED}.
     */
    public List<Download> list() {
        java.util.function.Supplier<List<Download>> source = listSource;
        return source != null ? List.copyOf(source.get()) : List.copyOf(order);
    }

    /** Profile-level supplier aggregating downloads across browsers on the same profile; see {@link #forProfile}. */
    private volatile java.util.function.Supplier<List<Download>> listSource;

    /**
     * Creates a profile-level {@code Downloads} view. <b>Internal use only</b>: constructed by
     * {@code Profile.downloads()} so {@code list()} aggregates downloads across all browsers opened
     * on that profile during the current session (including closed ones), ordered by browser
     * creation order and then each browser's download start order.
     */
    public static Downloads forProfile(java.util.function.Supplier<List<Download>> source) {
        Downloads downloads = new Downloads((type, body) -> CompletableFuture.completedFuture(
                new io.vlinx.webview.protocol.Message(MessageType.OK, 0, new byte[0])));
        downloads.listSource = java.util.Objects.requireNonNull(source, "source");
        return downloads;
    }

    /** Registers an observer notified whenever any download changes, invoked on the instance's event thread. */
    public void addObserver(Consumer<DownloadEvent> observer) {
        observers.add(observer);
    }

    public void removeObserver(Consumer<DownloadEvent> observer) {
        observers.remove(observer);
    }

    /** Dispatches a download message pushed by the host. Invoked by {@code Browser}. */
    public void onEvent(Message message) {
        if (message.type() == MessageType.DOWNLOAD_STARTED) {
            onStarted(message);
        } else {
            onUpdated(message);
        }
    }

    private void onStarted(Message message) {
        var reader = message.reader();
        long id = reader.i64();
        DownloadTarget target = new DownloadTarget(reader.string(), reader.string(),
                reader.string(), io.vlinx.webview.net.MimeType.fromEngine(reader.string()), reader.string(), reader.i64());
        Download download = new Download(channel, id, target);
        download.readerThread(readerThread);
        download.frame(frameResolver == null ? null : frameResolver.apply(target.originalUrl()));
        downloads.put(id, download);

        handlers.dispatch(id, download, decision -> {
        // Only record downloads that actually proceed in list(): requests canceled immediately
        // by the handler never started and should not clutter the active download list.
        if (decision.proceed()) {
            order.add(download);
        }
        byte[] body = new BodyWriter()
                .i64(id)
                .u8(decision.proceed() ? 1 : 0)
                .string(decision.path())
                .toBytes();
        channel.send(MessageType.DOWNLOAD_DECISION, body).exceptionally(e -> {
            System.err.println("[vlx-webview] Failed to send download decision: " + e);
            return null;
        });
        });
    }

    private void onUpdated(Message message) {
        var reader = message.reader();
        long id = reader.i64();
        DownloadState state = DownloadState.fromCode(reader.i32());
        boolean paused = reader.u8() != 0;
        long received = reader.i64();
        long total = reader.i64();
        long speed = reader.i64();
        int percent = reader.i32();
        String path = reader.string();
        DownloadInterruptReason reason = DownloadInterruptReason.fromCode(reader.i32());

        Download download = downloads.get(id);
        if (download == null) {
            // Received an update event before the start event. CEF documents that OnDownloadUpdated
            // may be called before OnBeforeDownload, so this is expected -- skip unknown IDs.
            return;
        }
        if (state != DownloadState.IN_PROGRESS) handlers.invalidate(id);
        DownloadEvent event = download.update(state, paused, received, total, speed, percent,
                path, reason);
        List<Consumer<DownloadEvent>> snapshot = new ArrayList<>(observers);
        for (Consumer<DownloadEvent> observer : snapshot) {
            observer.accept(event);
        }
    }
}
