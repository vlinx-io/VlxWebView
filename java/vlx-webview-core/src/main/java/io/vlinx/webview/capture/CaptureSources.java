package io.vlinx.webview.capture;

import java.util.List;

/**
 * Snapshot of capture sources currently available on the machine. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.capture.CaptureSources}.
 *
 * <p>Sources are enumerated live rather than cached: opening or closing windows and connecting or
 * disconnecting displays changes subsequent snapshots. Use {@link CaptureSource#id()} promptly
 * rather than caching it for later use.
 */
public record CaptureSources(List<CaptureSource> all, boolean screenRecordingPermitted) {

    public CaptureSources {
        all = List.copyOf(all);
    }

    /** Returns all available display screens. */
    public List<CaptureSource> screens() {
        return all.stream().filter(source -> source.type() == CaptureSourceType.SCREEN).toList();
    }

    /** Returns all available application windows. */
    public List<CaptureSource> applicationWindows() {
        return all.stream().filter(source -> source.type() == CaptureSourceType.WINDOW).toList();
    }

    /**
     * Returns capturable browser tab instances. Always returns an empty list.
     *
     * <p>Chromium represents tab capture internally via {@code DesktopMediaID::TYPE_WEB_CONTENTS},
     * which requires internal render process and main-frame routing IDs that CEF does not expose
     * ({@code CefFrame::GetIdentifier} uses CEF's own identifier format rather than Chromium's
     * internal routing ID).
     *
     * <p>To capture a browser instance's own rendered output, read pixels directly from shared
     * memory via {@code browser.frameBuffer()}.
     */
    public List<CaptureSource> browsers() {
        return List.of();
    }

    /**
     * Returns whether the operating system has granted Screen Recording permission to the host
     * process.
     *
     * <p>When {@code false} on macOS, screen capture cannot receive video frames and window titles
     * are redacted by the OS ({@link CaptureSource#name()} falls back to the application name).
     * Grant permission under System Settings -> Privacy &amp; Security -> Screen Recording and
     * restart the application.
     */
    @Override
    public boolean screenRecordingPermitted() {
        return screenRecordingPermitted;
    }
}
