package io.vlinx.webview.cast;

import java.util.concurrent.CompletableFuture;

/** Represents an active media casting session corresponding to a CEF media route. */
public final class CastSession {

    private final MediaCasting casting;
    private final String id;
    private final MediaReceiver receiver;
    private final String sourceId;
    private volatile boolean alive = true;

    CastSession(MediaCasting casting, String id, MediaReceiver receiver, String sourceId) {
        this.casting = casting;
        this.id = id;
        this.receiver = receiver;
        this.sourceId = sourceId;
    }

    /** Route identifier assigned by the engine. */
    public String id() {
        return id;
    }

    public MediaReceiver mediaReceiver() {
        return receiver;
    }

    /** Always returns {@link CastMode#PRESENTATION} because CEF supports only presentation routes. */
    public CastMode mode() {
        return CastMode.PRESENTATION;
    }

    /** Returns the cast media source URL. */
    public String description() {
        return sourceId;
    }

    /** Terminates the session. A {@code CastSessionStopped} event is emitted once termination completes. */
    public CompletableFuture<Void> stop() {
        return casting.terminate(this);
    }

    public boolean isAlive() {
        return alive;
    }

    void alive(boolean value) {
        this.alive = value;
    }

    /** Returns whether this session was started locally (always {@code true} for routes reported by the engine). */
    public boolean isLocal() {
        return true;
    }

    @Override
    public String toString() {
        return "CastSession " + id + " -> " + (receiver == null ? "?" : receiver.name()) + " (" + sourceId + ")";
    }
}
