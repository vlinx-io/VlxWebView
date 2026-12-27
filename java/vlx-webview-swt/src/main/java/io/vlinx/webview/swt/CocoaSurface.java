package io.vlinx.webview.swt;

import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.widgets.Display;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Reusable single-{@link Image} backing surface on macOS.
 *
 * <h2>Problem Solved</h2>
 *
 * <p>SWT's public API offers no way to mutate an existing {@link Image} in place, so the legacy
 * path had to allocate {@code new Image(display, imageData)} on every frame. That single call
 * allocates a fresh native bitmap (8.6 MB for a 900x600 logical window on a 2x Retina display),
 * wraps it in a new {@code NSImage}, and runs {@code ImageData.blit} -- a generic per-pixel mask
 * extraction and repacking loop across two million pixels, sixty times per second.
 *
 * <p>This class instead <b>allocates a single native bitmap, wraps it in an SWT {@link Image},
 * and overwrites its pixel buffer in place on each frame.</b> As long as dimensions do not change,
 * the same image is reused, avoiding per-frame allocations and replacing generic blitting with a
 * tight byte-swap loop.
 *
 * <h2>Pixel Layout and Byte Swapping</h2>
 *
 * <p>Shared memory stores pixels as four bytes B, G, R, A, whereas 8-bit-per-channel
 * {@code NSBitmapImageRep} only supports channel-ordered ARGB (alpha-first) or RGBA (alpha-last),
 * not BGRA. AppKit's {@code NSBitmapFormatThirtyTwoBitLittleEndian} flag only governs 16-bit and
 * 32-bit single-channel samples and is ignored for 8-bit samples.
 *
 * <p>We therefore configure alpha-first ARGB and reverse the four bytes of each pixel before
 * copying. Reading a BGRA pixel from shared memory as a little-endian {@code int} yields
 * {@code 0xAARRGGBB}; applying {@link Integer#reverseBytes} and writing it back in little-endian
 * order produces A, R, G, B bytes in memory via a vectorizable loop.
 *
 * <h2>Reflective Access</h2>
 *
 * <p>Constructing a native Cocoa bitmap requires {@code org.eclipse.swt.internal.cocoa} classes,
 * which <b>only exist in the macOS SWT JAR</b>. Referencing them directly would break compilation
 * under Windows and Linux Maven profiles. Using reflection keeps compilation platform-independent
 * and falls back cleanly at runtime if the classes are absent.
 *
 * <p>Reflection overhead during frame updates is negligible: only {@code bitmapData()} and
 * {@code memmove} are invoked once per frame, costing nanoseconds compared to copying megabytes
 * of pixel data.
 *
 * <h2>Runtime Verification</h2>
 *
 * <p>See {@link #verify()}: on first creation, a known test color is written and read back via
 * {@link Image#getImageData()}. If channel ordering or alpha does not match, this path disables
 * itself and falls back to per-frame {@link Image} creation.
 */
final class CocoaSurface {

    /**
     * {@code NSBitmapImageRep} format flag for alpha-first layout ({@code NSBitmapFormatAlphaFirst},
     * matching SWT's {@code OS.NSAlphaFirstBitmapFormat}).
     */
    private static final long BITMAP_FORMAT_ALPHA_FIRST = 1L;

    /** {@code NSImageCacheNever}: prevents AppKit from caching stale rendered frames after buffer updates. */
    private static final long IMAGE_CACHE_NEVER = 3L;

    /**
     * Feature switch: {@code -Dvlxwebview.swt.reuseImage=false} forces the legacy per-frame image path
     * for troubleshooting or A/B benchmarking.
     */
    private static final boolean ENABLED =
            !"false".equalsIgnoreCase(System.getProperty("vlxwebview.swt.reuseImage"));

    /** Resolved reflective Cocoa bindings, or {@code null} when unavailable. */
    private static final Cocoa COCOA = ENABLED ? Cocoa.resolve() : null;

    /** Cached result of one-time format verification on first surface creation. */
    private static Boolean usable;

    private final Object bitmapRep;
    private final Image image;
    private final int pixelCount;

    private CocoaSurface(Object bitmapRep, Image image, int pixelCount) {
        this.bitmapRep = bitmapRep;
        this.image = image;
        this.pixelCount = pixelCount;
    }

    /**
     * Creates a reusable surface, or returns {@code null} when unavailable (non-macOS platform,
     * incompatible SWT internals, or failed pixel layout verification) so the caller can fall back
     * to per-frame {@link Image} creation.
     *
     * @param width  width in physical pixels
     * @param height height in physical pixels
     */
    static CocoaSurface create(Display display, int width, int height) {
        if (COCOA == null || width <= 0 || height <= 0) {
            return null;
        }
        if (usable != null && !usable) {
            return null;
        }
        CocoaSurface surface = build(display, width, height);
        if (surface == null) {
            usable = Boolean.FALSE;
            return null;
        }
        if (usable == null) {
            usable = surface.verify();
            if (!usable) {
                System.err.println("[vlx-webview] SWT reusable image surface verification failed; falling back to per-frame Image allocation");
                surface.dispose();
                return null;
            }
        }
        return surface;
    }

    private static CocoaSurface build(Display display, int width, int height) {
        Object rep = null;
        Object nsImage = null;
        Image image = null;
        boolean ownsRep = false;
        boolean ownsImage = false;
        boolean success = false;
        try {
            rep = COCOA.repClass.getDeclaredConstructor().newInstance();
            COCOA.alloc.invoke(rep);
            ownsRep = true;
            rep = COCOA.initWithBitmapDataPlanes.invoke(rep,
                    0L, (long) width, (long) height, 8L, 4L,
                    true, false, COCOA.deviceRgbColorSpace,
                    BITMAP_FORMAT_ALPHA_FIRST, (long) width * 4, 32L);
            if (rep == null) {
                // When Cocoa init returns nil, the initializer has already released the receiver.
                ownsRep = false;
                return null;
            }

            nsImage = COCOA.imageClass.getDeclaredConstructor().newInstance();
            COCOA.alloc.invoke(nsImage);
            ownsImage = true;
            Object size = COCOA.sizeClass.getDeclaredConstructor().newInstance();
            COCOA.sizeWidth.setDouble(size, width);
            COCOA.sizeHeight.setDouble(size, height);
            nsImage = COCOA.initWithSize.invoke(nsImage, size);
            if (nsImage == null) {
                ownsImage = false;
                return null;
            }
            COCOA.addRepresentation.invoke(nsImage, rep);
            COCOA.setCacheMode.invoke(nsImage, IMAGE_CACHE_NEVER);
            COCOA.release.invoke(rep);
            ownsRep = false;

            image = (Image) COCOA.cocoaNew.invoke(null, display, SWT.BITMAP, nsImage);
            if (image != null) ownsImage = false; // SWT Image owns and releases NSImage from this point on.
            if (image == null || image.getBounds().width != width
                    || image.getBounds().height != height) return null;
            CocoaSurface surface = new CocoaSurface(rep, image, width * height);
            success = true;
            return surface;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            return null;
        } finally {
            if (!success) {
                if (image != null && !image.isDisposed()) image.dispose();
                else if (ownsImage) releaseReference(nsImage);
                if (ownsRep) releaseReference(rep);
            }
        }
    }

    private static void releaseReference(Object reference) {
        if (reference == null) return;
        try {
            COCOA.release.invoke(reference);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            // Public ImageData fallback remains active when internals are unavailable; do not retry release on unknown handles.
        }
    }

    /** Returns the backing {@link Image} for {@link org.eclipse.swt.graphics.GC#drawImage}. */
    Image image() {
        return image;
    }

    /**
     * Writes a frame into the native bitmap. Must only be called on the UI thread.
     *
     * <p>{@code pixels} contains {@code 0xAARRGGBB} ints produced by
     * {@link io.vlinx.webview.FrameBuffer#poll(int[])}. <b>The array is mutated in place</b>
     * to avoid allocating a scratch buffer, since it is overwritten on every frame poll.
     *
     * <p>Querying {@code bitmapData()} on every frame is intentional: AppKit treats that call as
     * a mutation signal and invalidates any internal cached representation, even though the
     * returned pointer itself does not change.
     */
    void write(int[] pixels) {
        for (int i = 0; i < pixelCount; i++) {
            pixels[i] = Integer.reverseBytes(pixels[i]);
        }
        try {
            long pointer = (long) COCOA.bitmapData.invoke(bitmapRep);
            COCOA.memmove.invoke(null, pointer, pixels, (long) pixelCount * 4);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Failed to write pixels to native bitmap", e);
        }
    }

    void dispose() {
        if (!image.isDisposed()) {
            image.dispose();
        }
    }

    /**
     * Verifies byte layout by writing known opaque and premultiplied translucent colors and
     * reading them back via SWT's {@link Image#getImageData()}.
     *
     * <p>Mismatched channel order (such as swapped red and blue channels) does not throw an
     * exception and can only be detected by comparing read-back values.
     */
    private boolean verify() {
        final int red = 0x2E;
        final int green = 0x86;
        final int blue = 0xC1;
        int[] probe = new int[pixelCount];
        java.util.Arrays.fill(probe, 0xFF000000 | (red << 16) | (green << 8) | blue);
        try {
            write(probe);
            ImageData data = image.getImageData();
            RGB actual = data.palette.getRGB(data.getPixel(0, 0));
            if (actual.red != red || actual.green != green || actual.blue != blue
                    || data.getAlpha(0, 0) != 255) return false;
            java.util.Arrays.fill(probe, 0x80400000);
            write(probe);
            data = image.getImageData();
            actual = data.palette.getRGB(data.getPixel(0, 0));
            return Math.abs(actual.red - 128) <= 1 && actual.green == 0 && actual.blue == 0
                    && data.getAlpha(0, 0) == 128;
        } catch (RuntimeException | Error e) {
            return false;
        }
    }

    /** Reflective Cocoa bindings; {@link #resolve()} returns {@code null} if any member cannot be resolved. */
    private static final class Cocoa {

        private final Class<?> repClass;
        private final Class<?> imageClass;
        private final Class<?> sizeClass;
        private final Method alloc;
        private final Method release;
        private final Method initWithBitmapDataPlanes;
        private final Method bitmapData;
        private final Method initWithSize;
        private final Method addRepresentation;
        private final Method setCacheMode;
        private final Method cocoaNew;
        private final Method memmove;
        private final Field sizeWidth;
        private final Field sizeHeight;
        private final Object deviceRgbColorSpace;

        private Cocoa(Class<?> repClass, Class<?> imageClass, Class<?> sizeClass,
                      Method alloc, Method release, Method initWithBitmapDataPlanes,
                      Method bitmapData, Method initWithSize, Method addRepresentation,
                      Method setCacheMode, Method cocoaNew, Method memmove,
                      Field sizeWidth, Field sizeHeight, Object deviceRgbColorSpace) {
            this.repClass = repClass;
            this.imageClass = imageClass;
            this.sizeClass = sizeClass;
            this.alloc = alloc;
            this.release = release;
            this.initWithBitmapDataPlanes = initWithBitmapDataPlanes;
            this.bitmapData = bitmapData;
            this.initWithSize = initWithSize;
            this.addRepresentation = addRepresentation;
            this.setCacheMode = setCacheMode;
            this.cocoaNew = cocoaNew;
            this.memmove = memmove;
            this.sizeWidth = sizeWidth;
            this.sizeHeight = sizeHeight;
            this.deviceRgbColorSpace = deviceRgbColorSpace;
        }

        static Cocoa resolve() {
            if (!"cocoa".equals(SWT.getPlatform())) {
                return null;
            }
            try {
                ClassLoader loader = SWT.class.getClassLoader();
                Class<?> repClass = Class.forName(
                        "org.eclipse.swt.internal.cocoa.NSBitmapImageRep", true, loader);
                Class<?> imageClass = Class.forName(
                        "org.eclipse.swt.internal.cocoa.NSImage", true, loader);
                Class<?> imageRepClass = Class.forName(
                        "org.eclipse.swt.internal.cocoa.NSImageRep", true, loader);
                Class<?> sizeClass = Class.forName(
                        "org.eclipse.swt.internal.cocoa.NSSize", true, loader);
                Class<?> objectClass = Class.forName(
                        "org.eclipse.swt.internal.cocoa.NSObject", true, loader);
                Class<?> stringClass = Class.forName(
                        "org.eclipse.swt.internal.cocoa.NSString", true, loader);
                Class<?> osClass = Class.forName(
                        "org.eclipse.swt.internal.cocoa.OS", true, loader);
                Class<?> cClass = Class.forName("org.eclipse.swt.internal.C", true, loader);

                return new Cocoa(
                        repClass,
                        imageClass,
                        sizeClass,
                        objectClass.getMethod("alloc"),
                        objectClass.getMethod("release"),
                        repClass.getMethod("initWithBitmapDataPlanes",
                                long.class, long.class, long.class, long.class, long.class,
                                boolean.class, boolean.class, stringClass,
                                long.class, long.class, long.class),
                        repClass.getMethod("bitmapData"),
                        imageClass.getMethod("initWithSize", sizeClass),
                        imageClass.getMethod("addRepresentation", imageRepClass),
                        imageClass.getMethod("setCacheMode", long.class),
                        Image.class.getMethod("cocoa_new",
                                org.eclipse.swt.graphics.Device.class, int.class, imageClass),
                        cClass.getMethod("memmove", long.class, int[].class, long.class),
                        sizeClass.getField("width"),
                        sizeClass.getField("height"),
                        osClass.getField("NSDeviceRGBColorSpace").get(null));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                return null;
            }
        }
    }
}
