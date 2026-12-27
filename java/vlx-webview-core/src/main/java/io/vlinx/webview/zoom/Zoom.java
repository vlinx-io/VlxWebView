package io.vlinx.webview.zoom;

import io.vlinx.webview.protocol.BodyWriter;
import io.vlinx.webview.protocol.HostChannel;
import io.vlinx.webview.protocol.Message;
import io.vlinx.webview.protocol.MessageType;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Page zoom controller obtained from {@code browser.zoom()}. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.zoom.Zoom}.
 *
 * <pre>{@code
 * browser.zoom().level(ZoomLevel.P_150);   // Zoom to 150%
 * browser.zoom().in();                      // Step up one preset level
 * browser.zoom().reset();                   // Reset to default level
 * }</pre>
 *
 * <h2>Zoom Level Scope</h2>
 *
 * <p>By default, zoom levels are remembered <b>per origin</b> ({@link ZoomMode#PER_ORIGIN}), matching
 * standard browser behavior: setting a site to 150% leaves other sites at 100%, and returning to
 * that site restores 150%. Switch to {@link ZoomMode#PER_BROWSER} to apply a single zoom level
 * across every page in this browser instance.
 *
 * <p>Changing the zoom mode clears previously remembered zoom levels and recalculates from the
 * current URL.
 *
 * <p>Synchronous getters and setters wait for host confirmation (up to 30 seconds) and must not be
 * called on the control channel reader thread or event thread; use the corresponding {@code *Async}
 * methods when non-blocking execution is needed. Calling after the browser is closed throws
 * {@link io.vlinx.webview.ObjectClosedException}.
 */
public final class Zoom {

    /** Zoom commands aligned with host-side values. */
    private static final int COMMAND_OUT = 0;
    private static final int COMMAND_RESET = 1;
    private static final int COMMAND_IN = 2;

    private final HostChannel channel;
    private final List<Consumer<ZoomLevel>> observers = new CopyOnWriteArrayList<>();

    private volatile ZoomMode mode = ZoomMode.PER_ORIGIN;
    private volatile boolean enabled = true;
    private volatile ZoomLevel defaultLevel = ZoomLevel.P_100;

    private final ZoomLevels zoomLevels = new ZoomLevels(this);
    private volatile io.vlinx.webview.Browser browser;
    private volatile java.util.function.BooleanSupplier mustNotBlock = () -> false;

    public Zoom(HostChannel channel) {
        this.channel = channel;
    }

    /** Binds the owning browser and blocking-thread guard. <b>Internal use only</b>, called by {@code Browser} after construction. */
    public void owner(io.vlinx.webview.Browser browser, java.util.function.BooleanSupplier mustNotBlock) {
        this.browser = browser;
        this.mustNotBlock = mustNotBlock;
    }

    /** Returns the browser that owns this zoom controller. */
    public io.vlinx.webview.Browser browser() {
        return browser;
    }

    /** Default zoom level and zoom change notifications; also returned by {@code profile.zoomLevels()}. */
    public ZoomLevels zoomLevels() {
        return zoomLevels;
    }

    /** Returns the current page's zoom level synchronously. */
    public ZoomLevel level() {
        return await(levelAsync());
    }

    /** Sets the current page to the specified zoom level synchronously. */
    public void level(ZoomLevel level) {
        await(levelAsync(level));
    }

    /** Zooms in by one preset step synchronously. */
    public void in() {
        await(inAsync());
    }

    /** Zooms out by one preset step synchronously. */
    public void out() {
        await(outAsync());
    }

    /** Resets zoom to the default level synchronously. */
    public void reset() {
        await(resetAsync());
    }

    /** Changes the zoom mode synchronously. */
    public void mode(ZoomMode mode) {
        await(modeAsync(mode));
    }

    void requireOpen() {
        io.vlinx.webview.Browser owner = browser;
        if (owner != null && !owner.isAlive()) throw new io.vlinx.webview.ObjectClosedException("Browser is already closed");
    }

    <T> T await(CompletableFuture<T> future) {
        requireOpen();
        if (mustNotBlock.getAsBoolean()) {
            throw new IllegalStateException("Cannot wait synchronously for zoom results on the control channel reader or event thread; use *Async methods instead");
        }
        try {
            return future.get(30, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for zoom result", e);
        } catch (java.util.concurrent.ExecutionException e) {
            requireOpen();
            Throwable cause = e.getCause() instanceof CompletionException c && c.getCause() != null ? c.getCause() : e.getCause();
            if (cause instanceof RuntimeException runtime) throw runtime;
            throw new IllegalStateException("Zoom operation failed: " + cause.getMessage(), cause);
        } catch (java.util.concurrent.TimeoutException e) {
            throw new IllegalStateException("Timed out waiting for zoom result", e);
        }
    }

    /**
     * Asynchronously queries the current page's zoom level.
     *
     * <p>Reads the live value from the engine rather than a local cache, because user actions on the
     * page (such as Ctrl + mouse wheel) can also change the zoom level directly in the engine.
     */
    public CompletableFuture<ZoomLevel> levelAsync() {
        return channel.send(MessageType.ZOOM_GET, new byte[0]).thenApply(this::adopt);
    }

    /** Asynchronously sets the current page to the specified zoom level. */
    public CompletableFuture<ZoomLevel> levelAsync(ZoomLevel level) {
        return channel.send(MessageType.ZOOM_SET, new BodyWriter().f64(level.value()).toBytes())
                .thenApply(this::adopt);
    }

    /** Asynchronously zooms in by one preset step matching standard browser menu presets; see {@link ZoomLevel#values()}. */
    public CompletableFuture<ZoomLevel> inAsync() {
        return command(COMMAND_IN);
    }

    /** Asynchronously zooms out by one preset step. */
    public CompletableFuture<ZoomLevel> outAsync() {
        return command(COMMAND_OUT);
    }

    /** Asynchronously resets zoom to the default level. */
    public CompletableFuture<ZoomLevel> resetAsync() {
        return command(COMMAND_RESET);
    }

    /** Returns whether zooming is enabled. When disabled, calls such as {@link #level(ZoomLevel)} and {@link #in()} become no-ops without throwing. */
    public boolean isEnabled() {
        return enabled;
    }

    /**
     * Disables zooming: resets the zoom level to the default and ignores subsequent zoom calls.
     *
     * <p><b>Ignored calls do not fail</b>: calling {@link #in()} returns normally while leaving the
     * zoom level unchanged. Synchronous; use {@link #disableAsync()} to avoid blocking. Check
     * {@link #isEnabled()} to inspect the current state.
     */
    public void disable() {
        await(disableAsync());
    }

    public CompletableFuture<Void> disableAsync() {
        enabled = false;
        return pushConfig();
    }

    /** Re-enables zooming synchronously. */
    public void enable() {
        await(enableAsync());
    }

    public CompletableFuture<Void> enableAsync() {
        enabled = true;
        return pushConfig();
    }

    public ZoomMode mode() {
        return mode;
    }

    /** Asynchronously changes the zoom mode, clearing remembered levels and recalculating from the current URL. */
    public CompletableFuture<Void> modeAsync(ZoomMode mode) {
        this.mode = mode;
        return pushConfig();
    }

    /** Returns the default zoom level applied to pages without an explicit custom level. */
    public ZoomLevel defaultLevel() {
        return defaultLevel;
    }

    public CompletableFuture<Void> defaultLevelAsync(ZoomLevel level) {
        this.defaultLevel = level;
        return pushConfig();
    }

    /**
     * Registers an observer notified on the browser's event thread whenever the zoom level changes.
     *
     * <p>Also fires when navigating to an origin with a previously remembered zoom level as that
     * level is reapplied.
     */
    public void addObserver(Consumer<ZoomLevel> observer) {
        observers.add(observer);
    }

    public void removeObserver(Consumer<ZoomLevel> observer) {
        observers.remove(observer);
    }

    /** Handles zoom change events pushed by the host. Invoked by {@code Browser}; not for caller use. */
    public void onEvent(Message message) {
        ZoomLevel level = ZoomLevel.of(message.reader().f64());
        for (Consumer<ZoomLevel> observer : observers) {
            observer.accept(level);
        }
        io.vlinx.webview.Browser owner = browser;
        String host = "";
        try {
            host = owner == null ? "" : java.util.Objects.toString(java.net.URI.create(owner.url()).getHost(), "");
        } catch (IllegalArgumentException ignored) {
            // Malformed URL has no host.
        }
        if (!host.isEmpty()) {
            zoomLevels.subscriptions.dispatch(new Changed(zoomLevels, level, io.vlinx.webview.net.Host.of(host)));
        }
    }

    private record Changed(ZoomLevels zoomLevels, ZoomLevel level, io.vlinx.webview.net.Host host)
            implements io.vlinx.webview.zoom.event.ZoomLevelChanged { }

    private CompletableFuture<ZoomLevel> command(int command) {
        return channel.send(MessageType.ZOOM_COMMAND, new BodyWriter().u8(command).toBytes())
                .thenApply(this::adopt);
    }

    private CompletableFuture<Void> pushConfig() {
        byte[] body = new BodyWriter()
                .i32(mode.code())
                .u8(enabled ? 1 : 0)
                .f64(defaultLevel.value())
                .toBytes();
        return channel.send(MessageType.ZOOM_CONFIG, body).thenAccept(this::adopt);
    }

    /** Unpacks a {@code ZOOM_LEVEL} response from the host: returns the active level and refreshes local cached state. */
    private ZoomLevel adopt(Message response) {
        if (response.type() == MessageType.ERROR) {
            throw new CompletionException(new IOException("Host error: " + response.reader().string()));
        }
        var reader = response.reader();
        ZoomLevel level = ZoomLevel.of(reader.f64());
        defaultLevel = ZoomLevel.of(reader.f64());
        enabled = reader.u8() != 0;
        mode = ZoomMode.fromCode(reader.i32());
        return level;
    }
}
