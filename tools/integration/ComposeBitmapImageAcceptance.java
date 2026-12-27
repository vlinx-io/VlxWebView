package io.vlinx.webview.integration;

import io.vlinx.webview.compose.graphics.BitmapImageKt;
import io.vlinx.webview.ui.Bitmap;
import java.awt.image.BufferedImage;
import java.util.Arrays;

/**
 * compose.graphics.toBufferedImage(Bitmap), pure values checked against the JxBrowser 9.5.0 compose jar run on this
 * machine with the same 3x2 BGRA premultiplied bitmap: a TYPE_CUSTOM image with premultiplied alpha over a 4-band
 * byte interleaved raster, the same ARGB values and raster samples; the pixels are copied; an empty bitmap throws
 * IllegalStateException("Bitmap size cannot be empty"), a 0x3 one IllegalArgumentException("w and h must be > 0").
 */
public final class ComposeBitmapImageAcceptance {
    private static int checks;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static String failure(Runnable action) {
        try {
            action.run();
            return "none";
        } catch (RuntimeException e) {
            return e.getClass().getName() + ": " + e.getMessage();
        }
    }

    public static void main(String[] args) {
        byte[] pixels = {0, 0, (byte) 255, (byte) 255, 0, (byte) 255, 0, (byte) 255, (byte) 255, 0, 0, (byte) 255,
                0, 0, (byte) 128, (byte) 128, 10, 20, 30, 40, 0, 0, 0, 0};
        BufferedImage image = BitmapImageKt.toBufferedImage(Bitmap.of(3, 2, pixels));
        check("TYPE_CUSTOM, premultiplied, 3x2 (as 9.5.0)", image.getType() == BufferedImage.TYPE_CUSTOM
                && image.isAlphaPremultiplied() && image.getWidth() == 3 && image.getHeight() == 2);
        check("color model: 32 bits, 4 components, translucent, alpha premultiplied (as 9.5.0)",
                image.getColorModel().getPixelSize() == 32 && image.getColorModel().getNumComponents() == 4
                        && image.getColorModel().getTransparency() == java.awt.Transparency.TRANSLUCENT
                        && image.getColorModel().hasAlpha() && image.getColorModel().isAlphaPremultiplied());
        check("4-band byte interleaved raster (as 9.5.0)", image.getRaster().getClass().getSimpleName().equals("ByteInterleavedRaster")
                && image.getRaster().getNumBands() == 4);
        StringBuilder rgb = new StringBuilder();
        for (int y = 0; y < 2; y++) for (int x = 0; x < 3; x++) rgb.append(String.format("%08X ", image.getRGB(x, y)));
        System.out.println("OBSERVED rgb " + rgb);
        check("getRGB as 9.5.0: FFFF0000 FF00FF00 FF0000FF 80FF0000 28BF8040 00000000",
                rgb.toString().equals("FFFF0000 FF00FF00 FF0000FF 80FF0000 28BF8040 00000000 "));
        int[] samples = image.getRaster().getPixels(0, 0, 3, 2, (int[]) null);
        check("raster samples (R,G,B,A) as 9.5.0", Arrays.equals(samples,
                new int[] {255, 0, 0, 255, 0, 255, 0, 255, 0, 0, 255, 255, 128, 0, 0, 128, 30, 20, 10, 40, 0, 0, 0, 0}));
        pixels[0] = 99;
        check("the pixels are copied: changing the bitmap's bytes afterwards leaves the image", image.getRGB(0, 0) == 0xFFFF0000);
        String empty = failure(() -> BitmapImageKt.toBufferedImage(Bitmap.empty()));
        check("empty bitmap: IllegalStateException with the 9.5.0 message",
                empty.equals("java.lang.IllegalStateException: Bitmap size cannot be empty"));
        String zeroWidth = failure(() -> BitmapImageKt.toBufferedImage(Bitmap.of(0, 3, new byte[0])));
        System.out.println("OBSERVED 0x3: " + zeroWidth);
        check("0x3 bitmap: IllegalArgumentException as 9.5.0", zeroWidth.equals("java.lang.IllegalArgumentException: w and h must be > 0"));
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
