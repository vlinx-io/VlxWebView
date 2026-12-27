package io.vlinx.webview.media;

/**
 * Describes a media input or output device. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.media.MediaDevice}.
 *
 * @param id   device identifier; stable within a single origin but differs across origins to prevent
 *             cross-site fingerprinting
 * @param name human-readable device label; <b>may be empty if camera/microphone permission has not
 *             been granted</b> (also for anti-fingerprinting)
 * @param type device category
 */
public record MediaDevice(String id, String name, MediaDeviceType type) {
}
