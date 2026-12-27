package io.vlinx.webview.javafx.graphics;

import io.vlinx.webview.ui.Bitmap;
import javafx.scene.image.Image;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;

/** Copies a premultiplied BGRA bitmap from the host into a JavaFX {@link Image}. */
public final class BitmapImage extends io.vlinx.webview.view.graphics.BitmapImage<Image> {
    private BitmapImage(Bitmap bitmap) {
        super(bitmap);
    }

    @Override
    protected Image createImage() {
        Bitmap bitmap = bitmap();
        WritableImage image = new WritableImage(bitmap.width(), bitmap.height());
        image.getPixelWriter().setPixels(0, 0, bitmap.width(), bitmap.height(),
                PixelFormat.getByteBgraPreInstance(), bitmap.pixels(), 0, bitmap.width() * 4);
        return image;
    }

    public static Image toToolkit(Bitmap bitmap) {
        return new BitmapImage(bitmap).toolkitImage();
    }
}
