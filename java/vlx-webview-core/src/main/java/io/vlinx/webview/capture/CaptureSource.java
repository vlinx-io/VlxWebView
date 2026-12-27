package io.vlinx.webview.capture;

/**
 * Describes an available desktop capture source. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.capture.CaptureSource}.
 *
 * @param type   whether this source is a screen or an application window
 * @param id     engine media identifier using Chromium's {@code DesktopMediaID} string format
 *               (for example {@code screen:1:0} or {@code window:12345:0}). Identifiers change
 *               across user sessions and window lifetimes; do not persist them across runs
 * @param name   human-readable display name (for example "Primary Display" for a screen, or the
 *               window title for a window; falls back to the application name on macOS when Screen
 *               Recording permission has not been granted; see
 *               {@link CaptureSources#screenRecordingPermitted()})
 * @param owner  owning application name for windows, or an empty string for screens
 * @param width  width in physical pixels
 * @param height height in physical pixels
 */
public record CaptureSource(CaptureSourceType type,
                            String id,
                            String name,
                            String owner,
                            int width,
                            int height) {

    /**
     * Returns a human-readable summary combining the owning application (if any) and source name.
     *
     * <p>Note: unlike JxBrowser's {@code CaptureSource.thumbnail()}, frame thumbnails are not
     * provided because capturing a preview frame requires Screen Recording permission, which is
     * often not yet granted at source-selection time.
     */
    public String describe() {
        return owner == null || owner.isEmpty() ? name : (owner + " - " + name);
    }
}
