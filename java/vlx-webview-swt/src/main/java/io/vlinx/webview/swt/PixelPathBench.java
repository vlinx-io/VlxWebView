package io.vlinx.webview.swt;

import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.PaletteData;
import org.eclipse.swt.widgets.Display;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.Arrays;

/**
 * Microbenchmark measuring per-frame CPU time spent converting in-memory pixels into an SWT
 * {@link Image} and drawing it, without launching a browser or opening a window.
 *
 * <pre>
 * java -XstartOnFirstThread -cp &lt;swt-module&gt;:&lt;swt-jar&gt; \
 *      io.vlinx.webview.swt.PixelPathBench [width] [height] [frames]
 * </pre>
 *
 * <p>Unlike the end-to-end {@code demo.SwtFrameBench} (which measures total process CPU and is
 * sensitive to background system load), this benchmark measures <b>current-thread CPU time only</b>
 * via {@link ThreadMXBean#getCurrentThreadCpuTime()}, yielding stable numbers regardless of other
 * processes on the machine.
 *
 * <p>Five operations are measured at 1800x1200 physical pixels by default (a 900x600 logical
 * window at 2x scale):
 *
 * <ol>
 *   <li><b>New image per frame</b> -- legacy path: copy into {@code byte[]} and call
 *       {@code new Image(display, imageData)}.</li>
 *   <li><b>Reuse image</b> -- current path: copy into {@code int[]}, byte-swap, and bulk-copy
 *       into the reusable native bitmap.</li>
 *   <li><b>Draw new image</b> and <b>Draw reused image</b> -- draw each image once per frame to
 *       verify that {@code GC.drawImage} does not regress when switching backing representations.</li>
 *   <li><b>Draw reused image (unsmoothed)</b> -- disable antialiasing and high-quality
 *       interpolation to measure the cost of smooth scaling.</li>
 * </ol>
 *
 * <p>Source pixels are generated deterministically with per-pixel variation rather than a solid
 * color so CPU caches and branch predictors do not produce artificially optimistic timings.
 *
 * <p><b>Internal benchmark utility, not part of the public module API.</b> Placed in this package
 * rather than {@code swt.demo} to access package-private {@link CocoaSurface}.
 */
public final class PixelPathBench {

    private static final PaletteData PALETTE =
            new PaletteData(0x0000FF00, 0x00FF0000, 0xFF000000);

    private PixelPathBench() {
    }

    public static void main(String[] args) {
        int width = args.length > 0 ? Integer.parseInt(args[0]) : 1800;
        int height = args.length > 1 ? Integer.parseInt(args[1]) : 1200;
        int frames = args.length > 2 ? Integer.parseInt(args[2]) : 300;

        Display display = new Display();
        byte[] sourceBytes = new byte[width * height * 4];
        int[] sourceInts = new int[width * height];
        for (int i = 0; i < sourceInts.length; i++) {
            // Multiply by a large prime and mask low bits so adjacent pixels vary rather than forming uniform runs.
            int value = (int) (0xFF000000L | ((i * 2654435761L) & 0x00FFFFFFL));
            sourceInts[i] = value;
            sourceBytes[i * 4] = (byte) (value);
            sourceBytes[i * 4 + 1] = (byte) (value >> 8);
            sourceBytes[i * 4 + 2] = (byte) (value >> 16);
            sourceBytes[i * 4 + 3] = (byte) (value >> 24);
        }

        System.out.printf("%dx%d physical pixels, %.1f MB per frame, %d frames each%n",
                width, height, sourceBytes.length / 1024.0 / 1024.0, frames);

        report("New image/frame", frames, legacy(display, width, height, sourceBytes, frames));
        report("Reuse image", frames, reuse(display, width, height, sourceInts, frames));

        Image made = new Image(display,
                new ImageData(width, height, 32, PALETTE, 4, sourceBytes));
        report("Draw new (smooth)", frames, draw(display, made, width, height, frames, true));
        made.dispose();

        CocoaSurface surface = CocoaSurface.create(display, width, height);
        if (surface == null) {
            System.out.println("Reusable surface path unavailable on this machine; skipping draw benchmarks for reused image");
        } else {
            surface.write(Arrays.copyOf(sourceInts, sourceInts.length));
            report("Draw reused (smooth)", frames,
                    draw(display, surface.image(), width, height, frames, true));
            report("Draw reused (fast)", frames,
                    draw(display, surface.image(), width, height, frames, false));
            surface.dispose();
        }
        display.dispose();
    }

    /** Legacy path: array copy plus {@code new Image} (including SWT's per-pixel blit conversion). */
    private static long legacy(Display display, int width, int height, byte[] source,
                               int frames) {
        byte[] scratch = new byte[source.length];
        ImageData data = new ImageData(width, height, 32, PALETTE, 4, scratch);
        Image[] current = new Image[1];
        Runnable once = () -> {
            System.arraycopy(source, 0, scratch, 0, source.length);
            Image next = new Image(display, data);
            if (current[0] != null) {
                current[0].dispose();
            }
            current[0] = next;
        };
        long cpu = measure(once, frames);
        if (current[0] != null) {
            current[0].dispose();
        }
        return cpu;
    }

    /** Reusable path: array copy, byte-order reversal, and bulk copy into the native bitmap. */
    private static long reuse(Display display, int width, int height, int[] source, int frames) {
        CocoaSurface surface = CocoaSurface.create(display, width, height);
        if (surface == null) {
            return -1;
        }
        int[] scratch = new int[source.length];
        long cpu = measure(() -> {
            System.arraycopy(source, 0, scratch, 0, source.length);
            surface.write(scratch);
        }, frames);
        surface.dispose();
        return cpu;
    }

    /** Draws the image scaled down by half into an off-screen canvas, matching BrowserCanvas.drawImage. */
    private static long draw(Display display, Image image, int width, int height, int frames,
                             boolean smooth) {
        Image canvas = new Image(display, width / 2, height / 2);
        GC gc = new GC(canvas);
        gc.setAntialias(smooth ? SWT.ON : SWT.OFF);
        gc.setInterpolation(smooth ? SWT.HIGH : SWT.NONE);
        long cpu = measure(
                () -> gc.drawImage(image, 0, 0, width, height, 0, 0, width / 2, height / 2),
                frames);
        gc.dispose();
        canvas.dispose();
        return cpu;
    }

    /**
     * Runs {@code once} {@code frames} times and returns elapsed current-thread CPU time in nanoseconds,
     * after a 10% warm-up pass so JIT compilation does not skew measurements.
     */
    private static long measure(Runnable once, int frames) {
        for (int i = 0; i < Math.max(10, frames / 10); i++) {
            once.run();
        }
        ThreadMXBean threads = ManagementFactory.getThreadMXBean();
        long start = threads.getCurrentThreadCpuTime();
        for (int i = 0; i < frames; i++) {
            once.run();
        }
        return threads.getCurrentThreadCpuTime() - start;
    }

    private static void report(String what, int frames, long cpuNanos) {
        if (cpuNanos < 0) {
            System.out.printf("%-20s unavailable%n", what);
            return;
        }
        double perFrameMillis = cpuNanos / 1e6 / frames;
        System.out.printf("%-20s %6.2f ms CPU/frame"
                        + " (%4.1f%% of one core at 30 fps, %4.1f%% at 60 fps)%n",
                what, perFrameMillis, perFrameMillis * 30 / 10, perFrameMillis * 60 / 10);
    }
}
