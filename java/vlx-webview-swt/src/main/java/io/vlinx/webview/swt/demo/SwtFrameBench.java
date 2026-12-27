package io.vlinx.webview.swt.demo;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.MacSurfaceLayer;
import io.vlinx.webview.RenderingMode;
import io.vlinx.webview.swt.BrowserView;
import io.vlinx.webview.swt.BrowserCanvas;

import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Monitor;
import org.eclipse.swt.widgets.Shell;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/**
 * End-to-end benchmark measuring JVM and native host CPU utilization for the SWT rendering pipeline.
 *
 * <pre>
 * java -XstartOnFirstThread -Djava.awt.headless=true \
 *      -cp &lt;core&gt;:&lt;swt-module&gt;:&lt;swt-jar&gt; \
 *      -Dvlxwebview.host=&lt;path-to-vlxhost&gt; \
 *      io.vlinx.webview.swt.demo.SwtFrameBench &lt;url&gt; &lt;seconds&gt;
 * </pre>
 *
 * <p>Runs the real {@link BrowserCanvas} (or {@link BrowserView} in windowed mode). By default,
 * off-screen mode uses the reusable image path; pass {@code -Dvlxwebview.swt.reuseImage=false} to
 * compare against per-frame {@code Image} allocation.
 *
 * <p>Standard benchmark parameters: 900x600 logical size on a 2x monitor, 4 ms poll interval via
 * {@code -Dvlxwebview.swt.pollIntervalMillis=4}, and target frame rate via
 * {@code -Dvlx.frameRate=60}.
 *
 * <p>CPU usage is reported separately for the JVM (via {@code OperatingSystemMXBean}) and the
 * native host process tree (via {@code ps}, summing main, GPU, renderer, and network subprocesses),
 * expressed as a percentage of a single CPU core.
 *
 * <p>When {@code -Dvlx.windowed=true} is set, launches in {@code HARDWARE_ACCELERATED} mode using
 * {@link BrowserView} (counting frames delivered to {@link MacSurfaceLayer} on macOS).
 */
public final class SwtFrameBench {

    private static final int WIDTH = 900;
    private static final int HEIGHT = 600;

    private SwtFrameBench() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("Usage: SwtFrameBench <url> <seconds>");
            System.exit(2);
        }
        String url = args[0];
        int seconds = Integer.parseInt(args[1]);
        int frameRate = Integer.getInteger("vlx.frameRate", 0);
        boolean reuse = !"false".equalsIgnoreCase(System.getProperty("vlxwebview.swt.reuseImage"));
        boolean windowed = Boolean.getBoolean("vlx.windowed");

        Path host = BrowserOptions.defaultHostExecutable();
        if (host == null) {
            System.err.println("Host executable not found; specify via -Dvlxwebview.host=<path>");
            System.exit(2);
        }
        Path runtime = Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-33", "runtime");
        Files.createDirectories(runtime);

        Display display = new Display();
        Monitor target = SwtScreen.secondary(display);
        double scale = target.getZoom() / 100.0;

        Browser browser = Browser.launch(BrowserOptions.builder()
                .instanceId("swt-bench")
                .runtimeDirectory(runtime)
                .hostExecutable(host)
                .url(url)
                .size(WIDTH, HEIGHT)
                .deviceScaleFactor(scale)
                .frameRate(frameRate)
                .renderingMode(windowed ? RenderingMode.HARDWARE_ACCELERATED : RenderingMode.OFF_SCREEN)
                .startupTimeout(Duration.ofSeconds(20))
                .build());

        Shell shell = new Shell(display);
        String path = windowed ? "windowed" : reuse ? "reuse-image" : "new-image-per-frame";
        shell.setText("VlxWebView SWT Frame Bench (" + path + ")");
        shell.setLayout(new FillLayout());
        BrowserCanvas canvas = windowed ? null : new BrowserCanvas(shell, browser);
        BrowserView view = windowed ? BrowserView.newInstance(shell, browser) : null;
        SwtScreen.place(shell, WIDTH, HEIGHT);
        shell.open();
        if (canvas != null) canvas.start();
        java.util.function.LongSupplier displayed = canvas != null ? canvas::framesDisplayed : () -> layerFrames(view);

        // Allow 2 seconds for page load and JIT warm-up before starting measurement.
        pump(display, shell, 2000);

        long hostPid = browser.hostProcessId();
        long startNanos = System.nanoTime();
        long jvmCpuStart = processCpuTime();
        long hostCpuStart = processCpuMillis(hostPid);
        long framesStart = displayed.getAsLong();

        pump(display, shell, seconds * 1000L);

        double elapsedSeconds = (System.nanoTime() - startNanos) / 1e9;
        long jvmCpuMillis = (processCpuTime() - jvmCpuStart) / 1_000_000;
        long hostCpuMillis = processCpuMillis(hostPid) - hostCpuStart;
        long frames = displayed.getAsLong() - framesStart;

        System.out.println("=== SWT " + path
                + ", target fps " + (frameRate > 0 ? frameRate : 30)
                + ", poll interval " + Integer.getInteger("vlxwebview.swt.pollIntervalMillis", 16)
                + " ms ===");
        System.out.printf("Elapsed %.1f s, displayed %d frames (%.1f fps)%n",
                elapsedSeconds, frames, frames / elapsedSeconds);
        System.out.printf("JVM CPU time: %d ms (%.1f%% of one core)%n",
                jvmCpuMillis, jvmCpuMillis / (elapsedSeconds * 10));
        System.out.printf("Host CPU time: %d ms (%.1f%% of one core)%n",
                hostCpuMillis, hostCpuMillis / (elapsedSeconds * 10));

        if (canvas != null) canvas.stop();
        if (!shell.isDisposed()) {
            shell.dispose();
        }
        browser.close();
        display.dispose();
        System.exit(0);
    }

    private static void pump(Display display, Shell shell, long millis) {
        long deadline = System.currentTimeMillis() + millis;
        while (System.currentTimeMillis() < deadline && !shell.isDisposed()) {
            if (!display.readAndDispatch()) {
                // Sleep until the next event; the poll timer wakes the loop every interval so deadline checks stay prompt.
                display.sleep();
            }
        }
    }

    /** Locates the host PID by matching the instance shared-memory path in its command line. */
    private static long hostProcessId(Browser browser) {
        String marker = "--vlx-shm-path=" + browser.instanceDirectory().resolve("frame.shm");
        return ProcessHandle.allProcesses()
                .filter(handle -> handle.info().commandLine().orElse("").contains(marker))
                .mapToLong(ProcessHandle::pid)
                .findFirst()
                .orElse(-1);
    }

    private static long processCpuTime() {
        java.lang.management.OperatingSystemMXBean bean =
                java.lang.management.ManagementFactory.getOperatingSystemMXBean();
        if (bean instanceof com.sun.management.OperatingSystemMXBean sun) {
            return sun.getProcessCpuTime();
        }
        return 0;
    }

    /** Returns the number of frames received by the macOS surface layer in windowed mode. */
    private static long layerFrames(BrowserView view) {
        for (org.eclipse.swt.widgets.Control child : view.getChildren()) {
            if (child.getData(MacSurfaceLayer.class.getName()) instanceof MacSurfaceLayer layer) return layer.stats().frames();
        }
        return 0;
    }

    /** Returns cumulative CPU time in milliseconds for {@code pid} and all of its descendant processes. */
    private static long processCpuMillis(long pid) {
        if (pid <= 0) {
            return 0;
        }
        long total = processOnlyCpuMillis(pid);
        for (ProcessHandle child : ProcessHandle.of(pid).map(h -> h.descendants().toList()).orElse(java.util.List.of())) {
            total += processOnlyCpuMillis(child.pid());
        }
        return total;
    }

    private static long processOnlyCpuMillis(long pid) {
        try {
            Process process = new ProcessBuilder("ps", "-o", "time=", "-p", String.valueOf(pid))
                    .redirectErrorStream(true).start();
            String text = new String(process.getInputStream().readAllBytes()).trim();
            process.waitFor();
            // Formatted as 0:01.23 or 1:02:03
            String[] parts = text.split(":");
            double value = 0;
            for (String part : parts) {
                value = value * 60 + Double.parseDouble(part);
            }
            return Math.round(value * 1000);
        } catch (Exception e) {
            return 0;
        }
    }
}
