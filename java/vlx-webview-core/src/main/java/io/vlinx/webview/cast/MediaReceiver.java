package io.vlinx.webview.cast;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/** A media receiver discovered on the local network (such as a Chromecast or DIAL device). */
public final class MediaReceiver {

    /** Device icon category, matching CEF's {@code cef_media_sink_icon_type_t}. */
    public enum IconType {
        CAST, CAST_AUDIO_GROUP, CAST_AUDIO, MEETING, HANGOUT, EDUCATION, WIRED_DISPLAY, GENERIC;

        static IconType of(int code) {
            return code >= 0 && code < values().length ? values()[code] : GENERIC;
        }
    }

    private final MediaCasting casting;
    private final String id;
    private final String name;
    private final IconType iconType;
    private final boolean cast;
    private final boolean dial;
    private volatile MediaReceiverState state = MediaReceiverState.AVAILABLE;

    MediaReceiver(MediaCasting casting, String id, String name, IconType iconType, boolean cast, boolean dial) {
        this.casting = casting;
        this.id = Objects.requireNonNull(id);
        this.name = name;
        this.iconType = iconType;
        this.cast = cast;
        this.dial = dial;
    }

    /** Device identifier assigned by the engine. */
    public String id() {
        return id;
    }

    public String name() {
        return name;
    }

    public IconType iconType() {
        return iconType;
    }

    public boolean isCast() {
        return cast;
    }

    public boolean isDial() {
        return dial;
    }

    /** Returns the current connection state of this receiver. */
    public MediaReceiverState state() {
        return state;
    }

    void state(MediaReceiverState value) {
        this.state = value;
    }

    /** Queries the engine asynchronously to check whether this receiver supports casting {@code source}. */
    public CompletableFuture<Boolean> supports(MediaSource source) {
        return casting.supports(this, source);
    }

    /** Convenience delegate for {@link MediaCasting#startPresentation}. */
    public CompletableFuture<CastSession> startPresentation(MediaSource source) {
        return casting.startPresentation(this, source);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof MediaReceiver that && id.equals(that.id);
    }

    @Override
    public int hashCode() {
        return id.hashCode();
    }

    @Override
    public String toString() {
        return "MediaReceiver " + name + " (" + id + ", " + state + ")";
    }
}
