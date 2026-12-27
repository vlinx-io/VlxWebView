package io.vlinx.webview;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Surface layer for macOS hardware-accelerated mode ({@link RenderingMode#HARDWARE_ACCELERATED}).
 * <b>Intended for UI toolkit integrations</b> rather than direct application use.
 *
 * <p>Because macOS does not allow embedding an {@code NSView} owned by one process inside a window
 * owned by another process, macOS hardware-accelerated mode renders into GPU-backed {@code IOSurface}
 * buffers in the host process and transfers each frame via Mach ports. This class attaches a {@code CALayer}
 * to the UI component's {@code NSView} and assigns the incoming {@code IOSurface} as its contents for direct
 * composition by WindowServer. Pixels never touch the CPU or JVM heap, while mouse, keyboard, and IME input
 * are still forwarded by the UI component (analogous to JxBrowser's {@code IoSurfaceRenderWidget}).
 *
 * <p>The native library {@code Contents/Frameworks/libvlxwebview-mac.dylib} inside the host app bundle is
 * loaded lazily on first use in hardware-accelerated mode. Its location can be overridden with the
 * {@code vlxwebview.macLayerLibrary} system property.
 *
 * <p>Both creation and closure must be invoked on the UI thread (the macOS main thread).
 */
public final class MacSurfaceLayer implements AutoCloseable {
    private static final AtomicLong SERVICES = new AtomicLong();
    private static volatile boolean loaded;

    private final Browser browser;
    private final CompletableFuture<Void> attached;
    private long handle;

    private MacSurfaceLayer(Browser browser, long handle, CompletableFuture<Void> attached) {
        this.browser = browser;
        this.handle = handle;
        this.attached = attached;
    }

    /**
     * Attaches a surface layer to {@code view} (native {@code NSView*} pointer) and instructs the host to start delivering frames.
     *
     * @throws UnsupportedRenderingModeException if the browser is not using {@link RenderingMode#HARDWARE_ACCELERATED}
     * @throws IllegalStateException             if not running on macOS, the native library cannot be loaded, or Mach service registration fails
     */
    public static MacSurfaceLayer attach(Browser browser, long view) {
        if (browser.renderingMode() != RenderingMode.HARDWARE_ACCELERATED) {
            throw new UnsupportedRenderingModeException(browser.renderingMode());
        }
        if (!io.vlinx.webview.os.Environment.isMac()) throw new IllegalStateException("MacSurfaceLayer is only supported on macOS");
        load(browser.options().hostExecutable());
        // Include PID and sequence number in the service name so multiple processes and views on the same machine never collide.
        String service = "io.vlinx.webview.surface." + ProcessHandle.current().pid() + "." + SERVICES.incrementAndGet();
        long handle = nCreate(view, service);
        if (handle == 0) throw new IllegalStateException("Failed to create surface layer: could not register surface service " + service);
        return new MacSurfaceLayer(browser, handle, browser.attachSurface(view, service));
    }

    /** Completes once the host confirms frame delivery has started, or exceptionally if the host cannot locate the surface service. */
    public CompletableFuture<Void> attached() {
        return attached;
    }

    /** Frame counters and delivery latency metrics (from host send to layer assignment) for diagnostics and verification. */
    public Stats stats() {
        long[] values = handle == 0 ? new long[7] : nStats(handle);
        return new Stats(values[0], values[1], values[2], (int) values[3], (int) values[4], values[5], values[6] != 0);
    }

    /**
     * @param frames               number of main-surface frames displayed
     * @param averageLatencyMicros average delivery latency in microseconds
     * @param maxLatencyMicros     maximum delivery latency in microseconds
     * @param width                width of the most recent frame in physical pixels
     * @param height               height of the most recent frame in physical pixels
     * @param popupFrames          number of popup-layer (e.g. dropdown) frames displayed
     * @param popupVisible         whether the popup layer is currently visible
     */
    public record Stats(long frames, long averageLatencyMicros, long maxLatencyMicros, int width, int height,
                        long popupFrames, boolean popupVisible) { }

    /**
     * Samples the {@code 0xAARRGGBB} pixel color of the currently displayed frame at physical coordinates
     * {@code (x, y)} relative to the top-left origin, or returns {@code -1} if no frame is present or out of bounds.
     * Intended for rendering verification; must be called on the UI thread.
     */
    public long sample(int x, int y) {
        return handle == 0 ? -1 : nSample(handle, x, y);
    }

    /** Stops frame delivery from the host and tears down the surface layer. Idempotent. */
    @Override
    public void close() {
        if (handle == 0) return;
        if (browser.isAlive()) browser.detachWindow().exceptionally(error -> null);
        nDestroy(handle);
        handle = 0;
    }

    private static synchronized void load(Path hostExecutable) {
        if (loaded) return;
        String configured = System.getProperty("vlxwebview.macLayerLibrary");
        // The host executable lives at vlxhost.app/Contents/MacOS/vlxhost; the dylib sits in Contents/Frameworks of the same bundle.
        Path library = configured != null ? Path.of(configured)
                : hostExecutable.toAbsolutePath().getParent().resolveSibling("Frameworks").resolve("libvlxwebview-mac.dylib");
        if (!Files.isRegularFile(library)) throw new IllegalStateException("Native library for hardware-accelerated mode not found: " + library);
        System.load(library.toString());
        loaded = true;
    }

    private static native long nCreate(long view, String service);

    private static native void nDestroy(long handle);

    private static native long[] nStats(long handle);

    private static native long nSample(long handle, int x, int y);
}
