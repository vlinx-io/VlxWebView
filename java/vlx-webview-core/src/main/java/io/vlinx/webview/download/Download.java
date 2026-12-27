package io.vlinx.webview.download;

import io.vlinx.webview.protocol.BodyWriter;
import io.vlinx.webview.protocol.HostChannel;
import io.vlinx.webview.protocol.MessageType;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Represents a single file download. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.download.Download}.
 *
 * <p>This object is <b>live</b>: its state and progress fields update automatically as the
 * download progresses, without re-fetching. To react to changes, subscribe by event type via
 * {@link #on} (e.g. {@code download.on(DownloadFinished.class, e -> ...)}).
 *
 * <p>{@link #pause()}, {@link #resume()}, and {@link #cancel()} block synchronously for host
 * confirmation (up to 10 seconds) and must not be called on the control channel reader thread;
 * use the corresponding {@code *Async} methods for non-blocking control.
 */
public final class Download implements io.vlinx.webview.event.Observable<io.vlinx.webview.download.event.DownloadEvent> {

    /** Download control action codes aligned with the native host. */
    private static final int ACTION_PAUSE = 0;
    private static final int ACTION_RESUME = 1;
    private static final int ACTION_CANCEL = 2;

    private final HostChannel channel;
    private final long id;
    private final DownloadTarget target;
    private final List<Consumer<DownloadEvent>> observers = new CopyOnWriteArrayList<>();
    private final io.vlinx.webview.EventSubscriptions<io.vlinx.webview.download.event.DownloadEvent> subscriptions =
            new io.vlinx.webview.EventSubscriptions<>();
    private volatile java.util.function.BooleanSupplier readerThread = () -> false;

    private volatile DownloadState state = DownloadState.IN_PROGRESS;
    private volatile boolean paused;
    /** Last paused state reported by the host, used to detect transitions into paused; {@link #paused} is updated eagerly after synchronous pause/resume confirmation. */
    private volatile boolean reportedPaused;
    private volatile long receivedBytes;
    private volatile long totalBytes;
    private volatile long currentSpeed;
    private volatile int percentComplete = -1;
    private volatile String fullPath = "";
    private volatile DownloadInterruptReason interruptReason = DownloadInterruptReason.NONE;

    public Download(HostChannel channel, long id, DownloadTarget target) {
        this.channel = channel;
        this.id = id;
        this.target = target;
        this.totalBytes = target.totalBytes();
    }

    /** Unique identifier of this download within the engine instance. */
    public long id() {
        return id;
    }

    private volatile io.vlinx.webview.frame.Frame frame;

    void frame(io.vlinx.webview.frame.Frame value) {
        this.frame = value;
    }

    /**
     * Frame that initiated the download. CEF does not expose the originating frame directly,
     * so this is resolved by comparing the download URL's origin with the main frame: returns
     * the main frame when same-origin, or empty otherwise.
     */
    public java.util.Optional<io.vlinx.webview.frame.Frame> frame() {
        return java.util.Optional.ofNullable(frame);
    }

    public DownloadTarget target() {
        return target;
    }

    public DownloadState state() {
        return state;
    }

    public boolean isPaused() {
        return paused;
    }

    /** Number of bytes received so far. */
    public long receivedBytes() {
        return receivedBytes;
    }

    /** Total number of bytes, or -1 if the server did not provide a content length. */
    public long totalBytes() {
        return totalBytes;
    }

    /** Current download speed in bytes per second. */
    public long currentSpeed() {
        return currentSpeed;
    }

    /** Completion percentage, or -1 if the total size is unknown. */
    public int percentComplete() {
        return percentComplete;
    }

    /** Destination path on disk, or {@code null} before writing begins. */
    public Path fullPath() {
        return fullPath.isEmpty() ? null : Path.of(fullPath);
    }

    /** Reason the download was interrupted, or {@link DownloadInterruptReason#NONE} if not interrupted. */
    public DownloadInterruptReason interruptReason() {
        return interruptReason;
    }

    /** Pauses the download; no-op if already paused or finished. */
    public void pause() {
        if (state == DownloadState.IN_PROGRESS && !paused) {
            await(pauseAsync());
            paused = true;   // Confirmed by host; subsequent progress updates will carry the same state
        }
    }

    /** Resumes the download; no-op if not paused or already finished. */
    public void resume() {
        if (state == DownloadState.IN_PROGRESS && paused) {
            await(resumeAsync());
            paused = false;
        }
    }

    /** Cancels the download; no-op if already finished (including already canceled). */
    public void cancel() {
        if (state == DownloadState.IN_PROGRESS) await(cancelAsync());
    }

    public CompletableFuture<Void> pauseAsync() {
        return control(ACTION_PAUSE);
    }

    public CompletableFuture<Void> resumeAsync() {
        return control(ACTION_RESUME);
    }

    public CompletableFuture<Void> cancelAsync() {
        return control(ACTION_CANCEL);
    }

    @Override
    public <E extends io.vlinx.webview.download.event.DownloadEvent> io.vlinx.webview.event.Subscription on(
            Class<E> eventClass, io.vlinx.webview.event.Observer<E> observer) {
        return subscriptions.register(eventClass, observer);
    }

    /** Sets the predicate checking whether the current thread is the control channel reader thread. Configured by {@link Downloads}. */
    void readerThread(java.util.function.BooleanSupplier check) {
        this.readerThread = check;
    }

    private void await(CompletableFuture<Void> future) {
        if (readerThread.getAsBoolean()) {
            throw new IllegalStateException("Cannot wait synchronously for a download operation on the control channel reader thread; use the *Async methods instead");
        }
        try {
            future.get(10, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for download operation", e);
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable cause = e.getCause() instanceof java.util.concurrent.CompletionException c && c.getCause() != null
                    ? c.getCause() : e.getCause();
            throw new IllegalStateException("Download operation failed: " + cause.getMessage(), cause);
        } catch (java.util.concurrent.TimeoutException e) {
            throw new IllegalStateException("Timed out waiting for download operation", e);
        }
    }

    /**
     * Registers an observer notified whenever this download changes, invoked on the instance's
     * event thread.
     *
     * <p>Attaching an observer after the download has already finished will not receive past
     * completion events. To avoid missing events, register the observer immediately inside
     * {@link DownloadHandler} when receiving the {@link Download}.
     */
    public void addObserver(Consumer<DownloadEvent> observer) {
        observers.add(observer);
    }

    public void removeObserver(Consumer<DownloadEvent> observer) {
        observers.remove(observer);
    }

    /** Applies a status update from the host. Invoked by {@link Downloads}; returns the dispatched event. */
    DownloadEvent update(DownloadState newState, boolean newPaused, long received, long total,
                         long speed, int percent, String path, DownloadInterruptReason reason) {
        boolean wasPaused = reportedPaused;
        reportedPaused = newPaused;
        state = newState;
        paused = newPaused;
        receivedBytes = received;
        totalBytes = total;
        currentSpeed = speed;
        percentComplete = percent;
        fullPath = path;
        interruptReason = reason;

        DownloadEvent event = switch (newState) {
            case COMPLETE -> new DownloadEvent.Finished(this);
            case CANCELLED -> new DownloadEvent.Canceled(this);
            case INTERRUPTED -> new DownloadEvent.Interrupted(this, reason);
            case IN_PROGRESS -> newPaused && !wasPaused
                    ? new DownloadEvent.Paused(this)
                    : new DownloadEvent.Updated(this);
        };
        for (Consumer<DownloadEvent> observer : observers) {
            observer.accept(event);
        }
        subscriptions.dispatch(typedEvent(event, received, total, speed, percent));
        return event;
    }

    /** Converts to a JxBrowser-shaped typed event; {@code Updated} snapshots the current metrics. */
    private io.vlinx.webview.download.event.DownloadEvent typedEvent(DownloadEvent event, long received, long total,
                                                                         long speed, int percent) {
        if (event instanceof DownloadEvent.Finished) return new FinishedEvent(this);
        if (event instanceof DownloadEvent.Canceled) return new CanceledEvent(this);
        if (event instanceof DownloadEvent.Paused) return new PausedEvent(this);
        if (event instanceof DownloadEvent.Interrupted interrupted) {
            return new InterruptedEvent(this, io.vlinx.webview.download.event.DownloadInterruptReason.of(interrupted.reason()));
        }
        java.util.Optional<io.vlinx.webview.ui.Progress> progress = percent < 0 || total <= 0 ? java.util.Optional.empty()
                : java.util.Optional.of(new FractionProgress(Math.min(1f, (float) received / total)));
        return new UpdatedEvent(this, speed, total, received, progress);
    }

    private record FinishedEvent(Download download) implements io.vlinx.webview.download.event.DownloadFinished { }

    private record CanceledEvent(Download download) implements io.vlinx.webview.download.event.DownloadCanceled { }

    private record PausedEvent(Download download) implements io.vlinx.webview.download.event.DownloadPaused { }

    private record InterruptedEvent(Download download, io.vlinx.webview.download.event.DownloadInterruptReason reason)
            implements io.vlinx.webview.download.event.DownloadInterrupted { }

    private record UpdatedEvent(Download download, long currentSpeed, long totalBytes, long receivedBytes,
                                java.util.Optional<io.vlinx.webview.ui.Progress> progress)
            implements io.vlinx.webview.download.event.DownloadUpdated { }

    private record FractionProgress(float value) implements io.vlinx.webview.ui.Progress {
        @Override
        public String toString() {
            return Float.toString(value);
        }
    }

    private CompletableFuture<Void> control(int action) {
        byte[] body = new BodyWriter().i64(id).u8(action).toBytes();
        return channel.send(MessageType.DOWNLOAD_CONTROL, body).thenAccept(response -> {
            if (response.type() == MessageType.ERROR) {
                throw new java.util.concurrent.CompletionException(
                        new java.io.IOException("Host error: " + response.reader().string()));
            }
        });
    }

    @Override
    public String toString() {
        return "Download#" + id + " " + state + " " + receivedBytes + "/" + totalBytes
                + " " + target.suggestedFileName();
    }
}
