package io.vlinx.webview.view.graphics;

import io.vlinx.webview.ui.Bitmap;
import java.util.Objects;

/** Common base class that converts a {@link Bitmap} into a UI toolkit image. */
public abstract class BitmapImage<I> {
    private final Bitmap bitmap;
    private final Object imageLock = new Object();
    private volatile I image;

    /** Stores a non-null bitmap with non-empty dimensions without invoking toolkit conversion eagerly. */
    protected BitmapImage(Bitmap bitmap) {
        this.bitmap = Objects.requireNonNull(bitmap, "bitmap");
        if (bitmap.size().isEmpty()) {
            throw new IllegalArgumentException("Bitmap size must not be empty");
        }
    }

    /** Creates an unscaled toolkit image on the calling thread; subclasses enforce toolkit threading requirements. */
    protected abstract I createImage();

    /** Returns the bitmap passed at construction without modifying pixels or scaling dimensions. */
    protected final Bitmap bitmap() {
        return bitmap;
    }

    /**
     * Returns the unscaled toolkit image, caching the first non-null conversion result.
     * Conversion exceptions or null results are not cached so subsequent calls can retry.
     * This method neither dispatches onto a UI thread nor disposes toolkit resources.
     */
    public final I toolkitImage() {
        I cached = image;
        if (cached == null) {
            synchronized (imageLock) {
                cached = image;
                if (cached == null) {
                    cached = createImage();
                    image = cached;
                }
            }
        }
        return cached;
    }
}
