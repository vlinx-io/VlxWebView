package io.vlinx.webview.media;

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
 * Controls and observes audio output for a page, obtained via {@code browser.audio()}.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.media.Audio}.
 *
 * <h2>Muting Is Free; Playback Observation Intercepts Output</h2>
 *
 * <p>{@link #mute()}, {@link #unmute()}, and {@link #isMuted()} delegate directly to CEF's
 * {@code SetAudioMuted} and have no side effects.
 *
 * <p>{@link #isPlaying()} and playback events work differently: they rely on CEF's audio stream
 * handler, and <b>once that handler is attached, audio is no longer played through the system
 * speakers</b> -- CEF routes the raw audio stream to the host instead of rendering it to output
 * devices. Consequently, playback observation is disabled by default; call
 * {@link #observePlayback(boolean)} explicitly to enable it when silent observation is acceptable.
 *
 * <p><b>Configure playback observation before loading the page.</b> CEF checks whether an audio
 * handler is installed only when creating the browser or renegotiating an audio stream, so toggling
 * it at runtime takes effect on the next page load.
 */
public final class Audio {

    private final HostChannel channel;
    private final List<Consumer<AudioEvent>> observers = new CopyOnWriteArrayList<>();

    private volatile boolean muted;
    private volatile boolean playing;
    private volatile boolean observing;

    public Audio(HostChannel channel) {
        this.channel = channel;
    }

    /** Mutes audio output while allowing media playback in the page to continue normally. */
    public CompletableFuture<Void> mute() {
        return setMuted(true);
    }

    public CompletableFuture<Void> unmute() {
        return setMuted(false);
    }

    public boolean isMuted() {
        return muted;
    }

    /**
     * Returns whether the page is currently producing audio.
     *
     * <p><b>Meaningful only when {@link #observePlayback(boolean)} is enabled</b>; always returns
     * {@code false} otherwise.
     */
    public boolean isPlaying() {
        return playing;
    }

    /** Returns whether playback state observation is currently enabled. */
    public boolean isObservingPlayback() {
        return observing;
    }

    /**
     * Enables or disables playback state observation. See the class documentation for the trade-off:
     * while enabled, audio is intercepted and will not play through the speakers.
     *
     * <p>Should be called before loading the page.
     */
    public CompletableFuture<Void> observePlayback(boolean observe) {
        return push(muted, observe);
    }

    /** Queries the current mute and playback state from the host and refreshes the local cache. */
    public CompletableFuture<Boolean> refresh() {
        return push(muted, observing).thenApply(ignored -> playing);
    }

    /** Registers a listener notified on the instance's event thread when audio playback starts or stops. */
    public void addObserver(Consumer<AudioEvent> observer) {
        observers.add(observer);
    }

    public void removeObserver(Consumer<AudioEvent> observer) {
        observers.remove(observer);
    }

    /** Dispatches an incoming playback state event from the host. Invoked internally by {@code Browser}. */
    public void onEvent(Message message) {
        var reader = message.reader();
        boolean nowPlaying = reader.u8() != 0;
        int sampleRate = reader.i32();
        int channels = reader.i32();
        playing = nowPlaying;
        AudioEvent event = nowPlaying
                ? new AudioEvent.StartedPlaying(sampleRate, channels)
                : new AudioEvent.StoppedPlaying();
        for (Consumer<AudioEvent> observer : observers) {
            observer.accept(event);
        }
    }

    private CompletableFuture<Void> setMuted(boolean value) {
        return push(value, observing);
    }

    private CompletableFuture<Void> push(boolean wantMuted, boolean wantObserve) {
        byte[] body = new BodyWriter()
                .u8(wantMuted ? 1 : 0)
                .u8(wantObserve ? 1 : 0)
                .toBytes();
        return channel.send(MessageType.AUDIO_CONFIG, body).thenAccept(response -> {
            if (response.type() == MessageType.ERROR) {
                throw new CompletionException(
                        new IOException("Host error: " + response.reader().string()));
            }
            var reader = response.reader();
            muted = reader.u8() != 0;
            playing = reader.u8() != 0;
            observing = reader.u8() != 0;
        });
    }
}
