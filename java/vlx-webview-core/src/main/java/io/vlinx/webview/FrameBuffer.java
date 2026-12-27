package io.vlinx.webview;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Reader side of the frame shared-memory region; one instance corresponds to one region.
 * See {@code docs/shared-memory-layout.md} for the layout, and {@code frame_writer.cc} in the host for the writer side.
 *
 * <p>The initial region is created and zeroed by the Java side while the host only maps it without creating it,
 * guaranteeing that the host never reads stale frames left over from a previous run.
 * Resizing requires swapping regions: the host creates the next region and sends its filename back to Java,
 * and Java deletes the old one after mapping the new one. Each instance is therefore single-use and replaced
 * whenever dimensions change rather than resized in place.
 *
 * <p>Distinguish the two coordinate spaces carefully. {@link #width()} and {@link #height()} are in
 * <b>physical pixels</b> (the actual dimensions of the pixel matrix in memory), whereas
 * {@link #logicalWidth()} and {@link #logicalHeight()} are in <b>logical pixels (DIP)</b> (the apparent size on screen).
 * On a 2x Retina display, logical dimensions are half of physical dimensions. Mouse event coordinates use logical pixels.
 *
 * <p>Not thread-safe; use only on the frame-polling thread.
 */
public final class FrameBuffer implements AutoCloseable {

    /** Four uint32 fields in the header: begin sequence, width, height, end sequence. */
    public static final int HEADER_SIZE = 16;

    private static final int OFFSET_SEQ_BEGIN = 0;
    private static final int OFFSET_WIDTH = 4;
    private static final int OFFSET_HEIGHT = 8;
    private static final int OFFSET_SEQ_END = 12;

    /** Maximum consecutive torn-frame retries per poll before deferring to the next polling cycle. */
    private static final int MAX_RETRY = 4;

    private final Path file;
    private final int width;
    private final int height;
    private final int logicalWidth;
    private final int logicalHeight;
    private final int scalePermille;
    /**
     * Opened via NIO FileChannel instead of RandomAccessFile: on Windows, FileChannel enables
     * FILE_SHARE_DELETE by default whereas RandomAccessFile does not. The host opens these files
     * on Windows with delete-on-close semantics, so opening without delete-sharing would fail with
     * a sharing violation.
     */
    private final FileChannel channel;
    private final MappedByteBuffer mapped;
    private final IntBuffer pixels;

    private long lastSequence;
    private long tornFrames;

    /** Computes the required shared-memory file size in bytes for the given physical pixel dimensions. */
    public static long sizeFor(int width, int height) {
        long pixels = (long) width * height;
        if (width <= 0 || height <= 0 || pixels > (Integer.MAX_VALUE - HEADER_SIZE) / 4) {
            throw new IllegalArgumentException("Shared memory dimensions must be positive and mapping cannot exceed 2 GiB");
        }
        return HEADER_SIZE + pixels * 4;
    }

    /**
     * Converts logical pixels to physical pixels. {@code PhysicalPixels} in the host's {@code protocol.cc}
     * uses the exact same formula; both sides must agree to the byte or memory mapping will fail on size mismatch.
     *
     * @param scalePermille scale factor in permille (1000 for 1x standard displays, 2000 for 2x Retina)
     */
    public static int physicalPixels(int logical, int scalePermille) {
        if (logical <= 0 || scalePermille <= 0) {
            throw new IllegalArgumentException("Logical dimensions and scale factor must be positive");
        }
        long physical = ((long) logical * scalePermille + 500) / 1000;
        if (physical <= 0 || physical > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Physical pixel dimension exceeds representable range");
        }
        return (int) physical;
    }

    /** Converts a floating-point scale factor to permille so floating-point values are avoided on the wire. */
    public static int toScalePermille(double scaleFactor) {
        return (int) Math.round(scaleFactor * 1000);
    }

    /** Creates a zeroed shared-memory file sized in physical pixels, truncating and clearing any existing file. */
    public static void createFile(Path file, int width, int height) throws IOException {
        long size = sizeFor(width, height);
        Files.createDirectories(file.getParent());
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "rw")) {
            raf.setLength(0);
            raf.setLength(size);
        }
    }

    /**
     * Maps a shared-memory frame region.
     *
     * @param width         physical pixel width, matching the pixel matrix width in the file
     * @param height        physical pixel height
     * @param logicalWidth  logical pixel width used for mouse coordinates
     * @param logicalHeight logical pixel height
     * @param scalePermille scale factor in permille
     */
    public static FrameBuffer open(Path file,
                                   int width,
                                   int height,
                                   int logicalWidth,
                                   int logicalHeight,
                                   int scalePermille) throws IOException {
        return new FrameBuffer(file, width, height, logicalWidth, logicalHeight, scalePermille);
    }

    private FrameBuffer(Path file,
                        int width,
                        int height,
                        int logicalWidth,
                        int logicalHeight,
                        int scalePermille) throws IOException {
        this.file = file;
        this.width = width;
        this.height = height;
        this.logicalWidth = logicalWidth;
        this.logicalHeight = logicalHeight;
        this.scalePermille = scalePermille;
        long size = sizeFor(width, height);
        if (logicalWidth <= 0 || logicalHeight <= 0 || scalePermille <= 0) {
            throw new IllegalArgumentException("Logical dimensions and scale factor must be positive");
        }
        this.channel = FileChannel.open(file, StandardOpenOption.READ);
        try {
            if (channel.size() < size) throw new IOException("Shared memory file is smaller than the declared frame size");
            this.mapped = channel.map(FileChannel.MapMode.READ_ONLY, 0, size);
        // Both processes run on the same machine and share native byte order (little-endian on arm64/x86_64).
        this.mapped.order(ByteOrder.nativeOrder());
        ByteBuffer pixelRegion = this.mapped.duplicate();
        pixelRegion.position(HEADER_SIZE);
            this.pixels = pixelRegion.slice().order(ByteOrder.nativeOrder()).asIntBuffer();
        } catch (IOException | RuntimeException | Error error) {
            try { channel.close(); } catch (IOException closing) { error.addSuppressed(closing); }
            throw error;
        }
    }

    /** Physical pixel width, i.e., the actual width of the pixel matrix in memory. */
    public int width() {
        return width;
    }

    /** Physical pixel height. */
    public int height() {
        return height;
    }

    /** Logical pixel (DIP) width on screen; mouse event coordinates are measured in this space. */
    public int logicalWidth() {
        return logicalWidth;
    }

    /** Logical pixel (DIP) height. */
    public int logicalHeight() {
        return logicalHeight;
    }

    /** Scale factor used when rendering this region (1.0 for standard displays, 2.0 for Retina). */
    public double scaleFactor() {
        return scalePermille / 1000.0;
    }

    /** Scale factor in protocol permille units, avoiding repeated floating-point rounding when forwarding. */
    public int scalePermille() {
        return scalePermille;
    }

    /** Path of the backing shared-memory file, useful for diagnostics. */
    public Path file() {
        return file;
    }

    /** Total number of torn frames detected and discarded so far. */
    public long tornFrames() {
        return tornFrames;
    }

    /**
     * Copies a newly available frame into {@code dst} and returns {@code true}, or returns {@code false}
     * if no new frame has arrived or the frame was torn across retries.
     *
     * <p>Each element of {@code dst} is a {@code 0xAARRGGBB} pixel: shared memory stores pixels in BGRA
     * byte order, which reads directly as {@code 0xAARRGGBB} ints on little-endian architectures without
     * per-pixel swizzling.
     */
    public boolean poll(int[] dst) {
        if (dst.length < width * height) {
            throw new IllegalArgumentException(
                    "Destination array too small: required " + (width * height) + ", actual " + dst.length);
        }
        for (int attempt = 0; attempt < MAX_RETRY; attempt++) {
            long sequence = mapped.getInt(OFFSET_SEQ_END) & 0xFFFFFFFFL;
            if (sequence == lastSequence) {
                return false;
            }
            pixels.get(0, dst, 0, width * height);
            // Re-check the begin sequence after copying: a mismatch means the host started writing the next frame mid-copy.
            long begin = mapped.getInt(OFFSET_SEQ_BEGIN) & 0xFFFFFFFFL;
            if (begin == sequence) {
                lastSequence = sequence;
                return true;
            }
            tornFrames++;
        }
        return false;
    }

    /**
     * Same as {@link #poll(int[])}, except pixels are copied into a byte array in raw BGRA byte order.
     *
     * <p>SWT {@code ImageData} and Skia bitmaps consume raw byte buffers, so copying directly avoids an
     * extra pass through an {@code int[]} intermediate buffer.
     */
    public boolean poll(byte[] dst) {
        int bytes = width * height * 4;
        if (dst.length < bytes) {
            throw new IllegalArgumentException(
                    "Destination array too small: required " + bytes + ", actual " + dst.length);
        }
        for (int attempt = 0; attempt < MAX_RETRY; attempt++) {
            long sequence = mapped.getInt(OFFSET_SEQ_END) & 0xFFFFFFFFL;
            if (sequence == lastSequence) {
                return false;
            }
            ByteBuffer source = mapped.duplicate().order(ByteOrder.nativeOrder());
            source.position(HEADER_SIZE);
            source.get(dst, 0, bytes);
            long begin = mapped.getInt(OFFSET_SEQ_BEGIN) & 0xFFFFFFFFL;
            if (begin == sequence) {
                lastSequence = sequence;
                return true;
            }
            tornFrames++;
        }
        return false;
    }

    /**
     * Copies the current frame in BGRA byte order <b>without advancing the last-read sequence counter</b>,
     * so UI polling via {@link #poll} still receives the frame. Retries if the host writes a new frame
     * mid-copy, and returns {@code false} if tearing persists across retries.
     */
    public boolean snapshot(byte[] dst) {
        int bytes = width * height * 4;
        if (dst.length < bytes) {
            throw new IllegalArgumentException("Destination array too small: required " + bytes + ", actual " + dst.length);
        }
        for (int attempt = 0; attempt < MAX_RETRY; attempt++) {
            long sequence = mapped.getInt(OFFSET_SEQ_END) & 0xFFFFFFFFL;
            ByteBuffer source = mapped.duplicate().order(ByteOrder.nativeOrder());
            source.position(HEADER_SIZE);
            source.get(dst, 0, bytes);
            long begin = mapped.getInt(OFFSET_SEQ_BEGIN) & 0xFFFFFFFFL;
            if (begin == sequence) {
                return true;
            }
            tornFrames++;
        }
        return false;
    }

    /**
     * Returns a zero-copy read-only view over the pixel region in shared memory, reading directly from
     * the memory written by the host.
     *
     * <p>Intended for UI toolkits that can wrap a direct buffer as an image source (such as JavaFX
     * {@code PixelBuffer}), enabling zero-copy GPU texture uploads directly from shared memory.
     *
     * <p>Returns a {@code duplicate} so caller position changes do not affect other readers. The buffer is
     * direct (memory-mapped) with capacity {@code width * height} ints, each holding a {@code 0xAARRGGBB} pixel.
     *
     * <p><b>Trade-off: frame tearing cannot be detected.</b> {@link #poll(int[])} detects mid-copy writes by
     * re-checking the sequence number after copying, whereas zero-copy wrapping delegates read timing to the UI
     * toolkit. Because a host frame write takes only 1-2 ms out of a ~33 ms frame interval, collisions are rare
     * and self-heal on the very next frame. Use {@link #poll(int[])} when strict tear-free frames are required.
     */
    public IntBuffer directPixels() {
        return pixels.duplicate();
    }

    /**
     * Checks whether a new frame has arrived without copying pixels, advancing the sequence counter when true.
     * Pair with {@link #directPixels()} to synchronize dirty-region invalidation with the host's frame cadence.
     */
    public boolean pollDirect() {
        long sequence = mapped.getInt(OFFSET_SEQ_END) & 0xFFFFFFFFL;
        if (sequence == lastSequence) {
            return false;
        }
        lastSequence = sequence;
        return true;
    }

    /**
     * Latest frame sequence written by the host. Comparing against displayed frames distinguishes host-side
     * rendering stalls from reader-side dropped frames.
     */
    public long hostSequence() {
        return mapped.getInt(OFFSET_SEQ_END) & 0xFFFFFFFFL;
    }

    /** Frame width actually written by the host; normally matches {@link #width()}. */
    public int renderedWidth() {
        return mapped.getInt(OFFSET_WIDTH);
    }

    public int renderedHeight() {
        return mapped.getInt(OFFSET_HEIGHT);
    }

    /**
     * Closes the file channel and deletes the backing shared-memory file. Called on the old region when swapping.
     *
     * <p>Java has no standard API to explicitly unmap a {@link MappedByteBuffer}, so the mapping itself is reclaimed
     * by GC, while unlinking the file immediately prevents disk residue and allows clean removal of the instance
     * directory. Any concurrent reader still accessing a closed region simply observes stale pixels without crashing.
     */
    @Override
    public void close() {
        try {
            channel.close();
        } catch (IOException ignored) {
            // Nothing to recover on close failure, and callers are unaffected.
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
            // Whole-directory cleanup on instance shutdown gets another chance to delete the file.
        }
    }
}
