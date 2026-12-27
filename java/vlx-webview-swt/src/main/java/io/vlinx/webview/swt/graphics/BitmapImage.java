package io.vlinx.webview.swt.graphics;

import io.vlinx.webview.ui.Bitmap;
import org.eclipse.swt.graphics.Device;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.PaletteData;
import java.util.Objects;

/** Creates SWT {@link Image} instances from a {@link Bitmap}; callers must use and dispose the returned resource on the {@link Device}'s thread. */
public final class BitmapImage extends io.vlinx.webview.view.graphics.BitmapImage<Image> {
    private final Device device;

    private BitmapImage(Device device, Bitmap bitmap) {
        super(bitmap);
        this.device = device;
    }

    @Override
    protected Image createImage() {
        Bitmap bitmap = bitmap();
        var source = bitmap.toImage();
        ImageData data = new ImageData(bitmap.width(), bitmap.height(), 32,
                new PaletteData(0xFF0000, 0xFF00, 0xFF));
        for (int y = 0; y < bitmap.height(); y++) {
            for (int x = 0; x < bitmap.width(); x++) {
                // SWT ImageData stores unpremultiplied RGB and separate alpha, converted via BufferedImage's ColorModel.
                int argb = source.getRGB(x, y);
                data.setPixel(x, y, argb & 0xFFFFFF);
                data.setAlpha(x, y, argb >>> 24);
            }
        }
        return new Image(device, data);
    }

    public static Image toToolkit(Device device, Bitmap bitmap) {
        Objects.requireNonNull(device, "device");
        return new BitmapImage(device, bitmap).toolkitImage();
    }
}
