package io.vlinx.webview.fullscreen;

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
 * HTML5 page content full-screen service, obtained from {@code browser.fullScreen()}.
 *
 * <p>Tracks <b>document content</b> full-screen state (such as clicking the full-screen button on a
 * video player or calling {@code element.requestFullscreen()}), which is distinct from the OS
 * window's full-screen state.
 *
 * <h2>Off-Screen Rendering Responsibilities</h2>
 *
 * <p>Because there is no native browser window, the engine does not automatically maximize the
 * embedding application window, nor does the viewport size change automatically. This service
 * provides two primitives so the embedding UI toolkit can coordinate window state:
 *
 * <ul>
 *   <li>Events notifying when page content enters or exits full-screen mode, allowing the host UI
 *       window to enter or leave OS full-screen mode if desired;</li>
 *   <li>A programmatic entry point to exit content full-screen mode ({@link #exit()}).</li>
 * </ul>
 */
public final class FullScreen implements io.vlinx.webview.event.Observable<io.vlinx.webview.fullscreen.event.FullScreenEvent> {

    private final HostChannel channel;
    private final List<Consumer<Boolean>> observers = new CopyOnWriteArrayList<>();
    private volatile boolean inFullScreen;
    private final io.vlinx.webview.EventSubscriptions<io.vlinx.webview.fullscreen.event.FullScreenEvent> subscriptions =
            new io.vlinx.webview.EventSubscriptions<>();
    private volatile io.vlinx.webview.Browser browser;
    private volatile java.util.function.BooleanSupplier mustNotBlock = () -> false;

    public FullScreen(HostChannel channel) {
        this.channel = channel;
    }

    /** Wired by {@link io.vlinx.webview.Browser} after construction; internal use only. */
    public void owner(io.vlinx.webview.Browser browser, java.util.function.BooleanSupplier mustNotBlock) {
        this.browser = browser;
        this.mustNotBlock = mustNotBlock;
    }

    /** Returns the browser that owns this full-screen service. */
    public io.vlinx.webview.Browser browser() {
        return browser;
    }

    @Override
    public <E extends io.vlinx.webview.fullscreen.event.FullScreenEvent> io.vlinx.webview.event.Subscription on(
            Class<E> eventClass, io.vlinx.webview.event.Observer<E> observer) {
        return subscriptions.register(eventClass, observer);
    }

    /** Returns whether page content is currently in full-screen mode. */
    public boolean isFullScreen() {
        return inFullScreen;
    }

    /**
     * Exits content full-screen mode, blocking until acknowledged by the host. No-op if not currently in full-screen mode.
     *
     * @throws IllegalStateException if called on the control channel reader thread or event thread
     */
    public void exit() {
        io.vlinx.webview.protocol.SyncWait.await(exitAsync(), mustNotBlock, "exiting full screen");
    }

    /** Asynchronous counterpart of {@link #exit()}. */
    public CompletableFuture<Void> exitAsync() {
        return channel.send(MessageType.FULLSCREEN_EXIT, new byte[0]).thenAccept(response -> {
            if (response.type() == MessageType.ERROR) {
                throw new CompletionException(
                        new IOException("Host error: " + response.reader().string()));
            }
        });
    }

    /**
     * Registers an observer notified when full-screen mode changes ({@code true} when entered,
     * {@code false} when exited). Runs on the instance event thread.
     */
    public void addObserver(Consumer<Boolean> observer) {
        observers.add(observer);
    }

    public void removeObserver(Consumer<Boolean> observer) {
        observers.remove(observer);
    }

    /** Handles a full-screen state change event pushed from the host. Internal use only. */
    public void onEvent(Message message) {
        boolean fullScreen = message.reader().u8() != 0;
        inFullScreen = fullScreen;
        for (Consumer<Boolean> observer : observers) {
            observer.accept(fullScreen);
        }
        FullScreen self = this;
        subscriptions.dispatch(fullScreen
                ? (io.vlinx.webview.fullscreen.event.FullScreenEntered) () -> self
                : (io.vlinx.webview.fullscreen.event.FullScreenExited) () -> self);
    }
}
