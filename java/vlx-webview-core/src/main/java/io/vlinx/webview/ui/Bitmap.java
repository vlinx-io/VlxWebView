package io.vlinx.webview.ui;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;

/**
 * A bitmap image, aligned with JxBrowser's {@code com.teamdev.jxbrowser.ui.Bitmap}.
 *
 * <p>Pixels are stored row by row in premultiplied BGRA order with one byte per channel,
 * matching host icons and shared-memory frame buffers.
 */
public record Bitmap(Size size, byte[] pixels) {

    public static Bitmap of(int width, int height, byte[] pixels) {
        return new Bitmap(Size.of(width, height), pixels);
    }

    public static Bitmap empty() {
        return new Bitmap(Size.empty(), new byte[0]);
    }

    public int width() {
        return size.width();
    }

    public int height() {
        return size.height();
    }

    /** Converts this bitmap to an image ready for Swing rendering, or {@code null} if empty. */
    public BufferedImage toImage() {
        if (width() <= 0 || height() <= 0) {
            return null;
        }
        BufferedImage image = new BufferedImage(width(), height(), BufferedImage.TYPE_INT_ARGB_PRE);
        int[] data = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
        for (int y = 0; y < height(); y++) {
            for (int x = 0; x < width(); x++) {
                int at = (y * width() + x) * 4;
                int argb = (pixels[at + 3] & 0xFF) << 24 | (pixels[at + 2] & 0xFF) << 16
                        | (pixels[at + 1] & 0xFF) << 8 | (pixels[at] & 0xFF);
                data[y * width() + x] = argb;
            }
        }
        return image;
    }

    @Override
    public String toString() {
        return "Bitmap " + size;
    }
}
