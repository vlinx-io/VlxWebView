package io.vlinx.webview.cast.event;

import io.vlinx.webview.cast.CastMode;
import io.vlinx.webview.cast.CastSession;
import io.vlinx.webview.cast.MediaReceiver;
import io.vlinx.webview.cast.ResultCode;

/**
 * Events emitted by {@code MediaCasting} and observed via {@code MediaCasting.addListener}.
 * Unifies receiver discovery and cast session lifecycle events into a single sealed hierarchy.
 */
public sealed interface CastEvent {

    /** Fired when a new media receiver is discovered on the local network. */
    record MediaReceiverDiscovered(MediaReceiver mediaReceiver) implements CastEvent {
    }

    /** Fired when a previously discovered media receiver is no longer available. */
    record MediaReceiverDisconnected(MediaReceiver mediaReceiver) implements CastEvent {
    }

    /** Fired when an active cast session is started or reported by the engine. */
    record CastSessionDiscovered(CastSession castSession) implements CastEvent {
    }

    /** Fired when a cast session has terminated. */
    record CastSessionStopped(CastSession castSession) implements CastEvent {
    }

    /** Fired when starting a cast session fails. */
    record CastSessionStartFailed(ResultCode code, String errorMessage, CastMode mode) implements CastEvent {
    }
}
