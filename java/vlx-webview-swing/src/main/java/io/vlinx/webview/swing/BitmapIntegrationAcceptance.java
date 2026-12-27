package io.vlinx.webview.swing;

import io.vlinx.webview.swing.graphics.BitmapImage;
import io.vlinx.webview.ui.Bitmap;
import java.awt.image.BufferedImage;
import java.util.Arrays;
import javax.swing.SwingUtilities;

/** Verifies public bitmap-to-AWT image conversion dimensions, pixels, and defensive copy boundaries on the EDT without launching a Browser. */
public final class BitmapIntegrationAcceptance {
    private static int checks;
    private static int failures;
    private static final int[] EXPECTED = {
            0xFF0000FF, 0x80800000, 0xFF78280A,
            0x00000000, 0xFF00FF00, 0x80004080
    };

    private static byte[] sample() {
        return new byte[] {
                (byte) 255, 0, 0, (byte) 255, 0, 0, 64, (byte) 128,
                10, 40, 120, (byte) 255, 0, 0, 0, 0,
                0, (byte) 255, 0, (byte) 255, 64, 32, 0, (byte) 128
        };
    }

    private static boolean samePixel(int actual, int expected) {
        if ((actual >>> 24) != (expected >>> 24)) return false;
        for (int shift : new int[] {16, 8, 0}) {
            if (Math.abs(((actual >>> shift) & 255) - ((expected >>> shift) & 255)) > 1) return false;
        }
        return true;
    }

    private static void check(String name, boolean accepted) {
        checks++;
        if (!accepted) failures++;
        System.out.println((accepted ? "PASS " : "FAIL ") + name);
    }

    private static boolean matches(BufferedImage image, int[] expected) {
        for (int i = 0; i < expected.length; i++) {
            if (!samePixel(image.getRGB(i % 3, i / 3), expected[i])) return false;
        }
        return true;
    }

    private static void runChecks() {
        byte[] bytes = sample();
        byte[] original = bytes.clone();
        BufferedImage image = BitmapImage.toToolkit(Bitmap.of(3, 2, bytes));
        check("Non-square bitmap preserves original width and height",
                image.getWidth() == 3 && image.getHeight() == 2);
        for (int i = 0; i < EXPECTED.length; i++) {
            check("Cross-row pixel " + i + " preserves color and alpha",
                    samePixel(image.getRGB(i % 3, i / 3), EXPECTED[i]));
        }
        check("Conversion does not mutate input bytes", Arrays.equals(bytes, original));
        Arrays.fill(bytes, (byte) 0);
        check("Returned image remains unchanged after mutating input array", matches(image, EXPECTED));
        BufferedImage next = BitmapImage.toToolkit(Bitmap.of(3, 2, new byte[24]));
        check("New transparent image is independent of previous image",
                matches(next, new int[6]) && matches(image, EXPECTED));
        boolean rejected = false;
        try { BitmapImage.toToolkit(Bitmap.empty()); }
        catch (IllegalArgumentException expected) { rejected = true; }
        check("Empty bitmap rejects conversion", rejected);
    }

    public static void main(String[] args) {
        try { SwingUtilities.invokeAndWait(BitmapIntegrationAcceptance::runChecks); }
        catch (Throwable error) { failures++; error.printStackTrace(System.err); }
        System.out.printf("CHECKS=%d FAILURES=%d%n", checks, failures);
        if (failures != 0) System.exit(1);
    }
}
