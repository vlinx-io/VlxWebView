package io.vlinx.webview.swt;

import io.vlinx.webview.swt.graphics.BitmapImage;
import io.vlinx.webview.ui.Bitmap;
import java.util.Arrays;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.widgets.Display;

/** Verifies public image conversion and resource disposal on the Display thread without creating a Browser or Shell. */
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

    private static int argb(ImageData image, int index) {
        int x = index % 3;
        int y = index / 3;
        var color = image.palette.getRGB(image.getPixel(x, y));
        return image.getAlpha(x, y) << 24 | color.red << 16 | color.green << 8 | color.blue;
    }

    private static boolean matches(ImageData image, int[] expected) {
        for (int i = 0; i < expected.length; i++) {
            if (!samePixel(argb(image, i), expected[i])) return false;
        }
        return true;
    }

    private static void runChecks(Display display) {
        byte[] bytes = sample();
        byte[] original = bytes.clone();
        Image image = BitmapImage.toToolkit(display, Bitmap.of(3, 2, bytes));
        Image next = null;
        try {
            ImageData pixels = image.getImageData();
            check("Non-square bitmap preserves original width and height", pixels.width == 3 && pixels.height == 2);
            for (int i = 0; i < EXPECTED.length; i++) {
                check("Cross-row pixel " + i + " preserves color and alpha", samePixel(argb(pixels, i), EXPECTED[i]));
            }
            check("Conversion does not mutate input bytes", Arrays.equals(bytes, original));
            Arrays.fill(bytes, (byte) 0);
            check("Mutating input after conversion leaves returned image unchanged", matches(image.getImageData(), EXPECTED));
            next = BitmapImage.toToolkit(display, Bitmap.of(3, 2, new byte[24]));
            check("New transparent image is independent of previous image",
                    matches(next.getImageData(), new int[6]) && matches(image.getImageData(), EXPECTED));
            boolean rejected = false;
            try { BitmapImage.toToolkit(display, Bitmap.empty()); }
            catch (IllegalArgumentException expected) { rejected = true; }
            check("Empty bitmap rejects conversion", rejected);
            image.dispose();
            check("Caller explicitly disposes image resource", image.isDisposed());
        } finally {
            if (!image.isDisposed()) image.dispose();
            if (next != null && !next.isDisposed()) next.dispose();
        }
    }

    public static void main(String[] args) {
        Display display = null;
        try { display = new Display(); runChecks(display); }
        catch (Throwable error) { failures++; error.printStackTrace(System.err); }
        finally { if (display != null && !display.isDisposed()) display.dispose(); }
        System.out.printf("CHECKS=%d FAILURES=%d%n", checks, failures);
        if (failures != 0) System.exit(1);
    }
}
