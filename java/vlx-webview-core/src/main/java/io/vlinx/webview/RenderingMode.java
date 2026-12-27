package io.vlinx.webview;

/**
 * Browser rendering mode. Matches JxBrowser's {@code com.teamdev.jxbrowser.engine.RenderingMode}
 * in enum constants and declaration order.
 *
 * <p>Defaults to {@link #OFF_SCREEN}, where the engine renders off-screen in the host process and
 * transfers frames to Java UI components. {@link #HARDWARE_ACCELERATED} is supported by the SWT
 * {@code BrowserView} widget (on Windows, Linux X11, and macOS).
 */
public enum RenderingMode {
    /**
     * Renders directly into a native surface attached to the UI component: scrolling, IME, and HiDPI
     * scaling are handled natively by Chromium, and lightweight UI widgets cannot be overlaid on top.
     * Currently supported by SWT {@code BrowserView}. On macOS, GPU textures from the host are composited
     * onto a native CALayer attached to the component (see {@link MacSurfaceLayer}) while input is forwarded
     * by the component.
     */
    HARDWARE_ACCELERATED,
    /** Renders off-screen in the host process and delivers frames to the Java UI component. */
    OFF_SCREEN
}
