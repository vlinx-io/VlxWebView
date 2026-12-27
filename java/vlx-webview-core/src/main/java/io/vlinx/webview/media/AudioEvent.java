package io.vlinx.webview.media;

/**
 * Event fired when a page starts or stops playing audio. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.media.event.AudioStartedPlaying} and {@code AudioStoppedPlaying}.
 */
public sealed interface AudioEvent {

    /**
     * Audio playback started.
     *
     * @param sampleRate audio sample rate in Hz
     * @param channels   number of audio channels
     */
    record StartedPlaying(int sampleRate, int channels) implements AudioEvent {
    }

    /** Audio playback stopped. */
    record StoppedPlaying() implements AudioEvent {
    }
}
