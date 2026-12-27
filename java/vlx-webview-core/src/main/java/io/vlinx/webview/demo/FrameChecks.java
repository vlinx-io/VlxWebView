package io.vlinx.webview.demo;

import io.vlinx.webview.FrameBuffer;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Shared pixel-buffer verification helpers used by the UI toolkit acceptance suites.
 *
 * <p>All checks operate purely on a raw {@code int[]} pixel array and dimensions, independent of
 * any UI toolkit: JavaFX {@code WritableImage}, SWT {@code Image}, and Compose {@code ImageBitmap}
 * all read from the same underlying shared-memory frame buffer, so inspecting the shared-memory
 * buffer directly keeps verification uniform across toolkits.
 *
 * <p><b>No native windowing subsystem is touched here.</b> Saving PNGs uses {@code BufferedImage}
 * and {@code ImageIO}, which are pure in-memory containers and Java encoders that do not initialize
 * AWT windows. This is critical for SWT on macOS under {@code -XstartOnFirstThread}, where the AWT
 * windowing toolkit cannot start and invoking the Java2D rendering pipeline ({@code Graphics2D})
 * fails because the process manager is already initialized; bilinear scaling in {@link #scaleTo}
 * is therefore computed directly in Java.
 */
public final class FrameChecks {

    private FrameChecks() {
    }

    /** Copies the current frame from shared memory as an array of {@code 0xAARRGGBB} pixels. */
    public static int[] read(FrameBuffer region) {
        int[] pixels = new int[region.width() * region.height()];
        region.directPixels().get(0, pixels, 0, pixels.length);
        return pixels;
    }

    /** Returns the RGB channels ({@code 0xRRGGBB}) at {@code (x, y)} for comparison with color constants. */
    public static int rgbAt(int[] pixels, int width, int x, int y) {
        return pixels[y * width + x] & 0xFFFFFF;
    }

    /**
     * Checks whether two RGB colors are within {@code tolerance} on every channel.
     *
     * <p>Exact equality is not required because subpixel antialiasing and color management can
     * shift rendered CSS color values by a few units per channel.
     */
    public static boolean colorClose(int actual, int expected, int tolerance) {
        return Math.abs(((actual >> 16) & 0xFF) - ((expected >> 16) & 0xFF)) <= tolerance
                && Math.abs(((actual >> 8) & 0xFF) - ((expected >> 8) & 0xFF)) <= tolerance
                && Math.abs((actual & 0xFF) - (expected & 0xFF)) <= tolerance;
    }

    /** Checks whether the frame is uniform in color by strided sampling. */
    public static boolean isBlank(int[] pixels, int width, int height) {
        int first = pixels[0];
        for (int y = 0; y < height; y += 7) {
            for (int x = 0; x < width; x += 7) {
                if (pixels[y * width + x] != first) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Checks whether two frames have identical RGB pixels across the entire buffer. */
    public static boolean same(int[] a, int[] b) {
        if (a.length != b.length) {
            return false;
        }
        for (int i = 0; i < a.length; i++) {
            if ((a[i] & 0xFFFFFF) != (b[i] & 0xFFFFFF)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Computes the mean horizontal luminance difference between adjacent pixels, multiplied by 100.
     * <b>Higher values indicate sharper high-frequency detail.</b>
     *
     * <p>Used to verify HiDPI/Retina crispness: at 2x physical dimensions, native 2x text rendering
     * produces crisp glyph edges whereas 1x rendering upscaled to 2x produces blurred gradients with
     * noticeably lower adjacent-pixel luminance differences.
     */
    public static double edgeEnergy(int[] pixels, int width, int height) {
        long total = 0;
        long count = 0;
        for (int y = 0; y < height; y++) {
            int previous = luminance(pixels[y * width]);
            for (int x = 1; x < width; x++) {
                int current = luminance(pixels[y * width + x]);
                total += Math.abs(current - previous);
                previous = current;
                count++;
            }
        }
        return count == 0 ? 0 : (double) total / count * 100;
    }

    private static int luminance(int argb) {
        return (((argb >> 16) & 0xFF) * 299 + ((argb >> 8) & 0xFF) * 587 + (argb & 0xFF) * 114) / 1000;
    }

    /**
     * Scales an image to the target dimensions using bilinear interpolation for sharpness comparison.
     *
     * <p>Interpolation is computed directly rather than via {@code Graphics2D} so that SWT tests
     * running under {@code -XstartOnFirstThread} on macOS never trigger Java2D/AWT initialization.
     */
    public static int[] scaleTo(int[] pixels, int width, int height, int targetWidth, int targetHeight) {
        int[] result = new int[targetWidth * targetHeight];
        // Center-aligned sampling: map each destination pixel center back to source coordinates and blend its four neighbors.
        double scaleX = (double) width / targetWidth;
        double scaleY = (double) height / targetHeight;
        for (int y = 0; y < targetHeight; y++) {
            double sourceY = (y + 0.5) * scaleY - 0.5;
            int y0 = clamp((int) Math.floor(sourceY), 0, height - 1);
            int y1 = clamp(y0 + 1, 0, height - 1);
            double weightY = sourceY - Math.floor(sourceY);
            for (int x = 0; x < targetWidth; x++) {
                double sourceX = (x + 0.5) * scaleX - 0.5;
                int x0 = clamp((int) Math.floor(sourceX), 0, width - 1);
                int x1 = clamp(x0 + 1, 0, width - 1);
                double weightX = sourceX - Math.floor(sourceX);
                result[y * targetWidth + x] = blend(
                        pixels[y0 * width + x0], pixels[y0 * width + x1],
                        pixels[y1 * width + x0], pixels[y1 * width + x1],
                        weightX, weightY);
            }
        }
        return result;
    }

    /** Bilinearly blends four corner pixels per RGB channel using horizontal and vertical weights. */
    private static int blend(int topLeft, int topRight, int bottomLeft, int bottomRight,
                             double weightX, double weightY) {
        int result = 0;
        for (int shift = 16; shift >= 0; shift -= 8) {
            double top = channel(topLeft, shift) * (1 - weightX) + channel(topRight, shift) * weightX;
            double bottom =
                    channel(bottomLeft, shift) * (1 - weightX) + channel(bottomRight, shift) * weightX;
            int value = (int) Math.round(top * (1 - weightY) + bottom * weightY);
            result |= clamp(value, 0, 255) << shift;
        }
        return result;
    }

    private static int channel(int argb, int shift) {
        return (argb >> shift) & 0xFF;
    }

    private static int clamp(int value, int low, int high) {
        return Math.max(low, Math.min(high, value));
    }

    /** Writes the pixel buffer to a PNG file for offline visual inspection. */
    public static void savePng(int[] pixels, int width, int height, Path file) throws IOException {
        Files.createDirectories(file.getParent());
        ImageIO.write(toImage(pixels, width, height), "png", file.toFile());
        System.out.println("Saved " + file.getFileName());
    }

    private static BufferedImage toImage(int[] pixels, int width, int height) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, width, height, pixels, 0, width);
        return image;
    }
}
