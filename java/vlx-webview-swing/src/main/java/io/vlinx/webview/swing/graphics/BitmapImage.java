package io.vlinx.webview.swing.graphics;

import io.vlinx.webview.ui.Bitmap;
import java.awt.image.BufferedImage;

/** Converts a premultiplied BGRA host bitmap into a standalone Swing image. */
public final class BitmapImage extends io.vlinx.webview.view.graphics.BitmapImage<BufferedImage> {
    private BitmapImage(Bitmap bitmap) {
        super(bitmap);
    }

    @Override
    protected BufferedImage createImage() {
        return bitmap().toImage();
    }

    public static BufferedImage toToolkit(Bitmap bitmap) {
        return new BitmapImage(bitmap).toolkitImage();
    }
}
