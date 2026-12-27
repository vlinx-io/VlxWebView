package io.vlinx.webview.capture;

import io.vlinx.webview.protocol.BodyWriter;
import io.vlinx.webview.protocol.HostChannel;
import io.vlinx.webview.protocol.MessageType;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * Represents an active screen capture session. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.capture.CaptureSession}.
 */
public final class CaptureSession {

    private final HostChannel channel;
    private final long id;
    private final CaptureSource source;
    private final boolean audio;
    private volatile boolean active = true;

    public CaptureSession(HostChannel channel, long id, CaptureSource source, boolean audio) {
        this.channel = channel;
        this.id = id;
        this.source = source;
        this.audio = audio;
    }

    /** Session identifier, scoped to the owning browser instance. */
    public long id() {
        return id;
    }

    /**
     * Returns the source being captured.
     *
     * <p>When started with {@link CaptureDecision#engineDefault()}, {@link CaptureSource#id()} is
     * empty because the engine selects the primary screen internally without exposing a media ID.
     */
    public CaptureSource source() {
        return source;
    }

    /** Returns whether audio is being captured in this session. */
    public boolean audioCaptured() {
        return audio;
    }

    /** Returns whether this session is still active. Becomes {@code false} once the track stops. */
    public boolean isActive() {
        return active;
    }

    /**
     * Stops this capture session. The corresponding media track in the page transitions to the
     * {@code ended} state, equivalent to clicking "Stop sharing" in a browser.
     *
     * <p>Emits a {@link CaptureEvent.Stopped} event once stopped. Stopping an already stopped
     * session completes exceptionally.
     */
    public CompletableFuture<Void> stop() {
        byte[] body = new BodyWriter().i64(id).toBytes();
        return channel.send(MessageType.CAPTURE_STOP, body).thenAccept(response -> {
            if (response.type() == MessageType.ERROR) {
                throw new CompletionException(
                        new IOException("Host error: " + response.reader().string()));
            }
        });
    }

    /** Invoked internally by {@link ScreenCapture} upon receiving a stop event. */
    void markStopped() {
        active = false;
    }
}
