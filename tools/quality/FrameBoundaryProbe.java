package io.vlinx.webview.quality;

import io.vlinx.webview.FrameBuffer;
import com.sun.management.UnixOperatingSystemMXBean;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Locale;

/** Verifies size calculations, failure paths, and both copy interfaces on the real reader using small temp files. */
public final class FrameBoundaryProbe {
    private static int passed, failed, unverified;
    @FunctionalInterface interface Check { void run() throws Exception; }
    static final class Unverified extends Exception { Unverified(String reason) { super(reason); } }
    static void log(String level, String format, Object... args) {
        System.out.printf("%s [%-5s] [system] %s%n", LocalDateTime.now().format(
                DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")), level, String.format(Locale.ROOT, format, args));
    }
    static void require(boolean condition, String reason) { if (!condition) throw new AssertionError(reason); }
    static void rejected(Check operation) throws Exception {
        try { operation.run(); throw new AssertionError("unrepresentable or invalid dimensions accepted"); }
        catch (IllegalArgumentException | ArithmeticException expected) { }
    }
    static long descriptors() {
        var bean = ManagementFactory.getOperatingSystemMXBean();
        return bean instanceof UnixOperatingSystemMXBean unix ? unix.getOpenFileDescriptorCount() : -1;
    }
    static void test(String name, Check operation) {
        long start = System.nanoTime();
        try { operation.run(); passed++; log("INFO", "case=%s status=PASS durationMs=%d", name, (System.nanoTime()-start)/1_000_000); }
        catch (Unverified error) { unverified++; log("WARN", "case=%s status=UNVERIFIED reason=%s", name, error.getMessage()); }
        catch (Throwable error) { failed++; log("ERROR", "case=%s status=FAIL durationMs=%d", name, (System.nanoTime()-start)/1_000_000); error.printStackTrace(System.out); }
    }
    public static void main(String[] args) throws Exception {
        Path directory = Files.createTempDirectory("vlx-frame-boundary-");
        try {
            test("frame-size-wide-arithmetic", () -> {
                require(FrameBuffer.sizeFor(2, 2) == 32, "small frame size mismatch");
                // This vector exceeds int multiplication range without allocating or mapping a file; rejecting unsupported mapping sizes is allowed.
                try { require(FrameBuffer.sizeFor(46341, 46341) == 8589953140L, "int product overflowed before widening"); }
                catch (IllegalArgumentException expected) { }
            });
            test("frame-size-long-overflow", () -> rejected(() -> FrameBuffer.sizeFor(Integer.MAX_VALUE, Integer.MAX_VALUE)));
            test("frame-scale-valid-rounding", () -> {
                require(FrameBuffer.physicalPixels(641, 1500) == 962, "scale rounding mismatch");
                require(FrameBuffer.physicalPixels(1024, 2000) == 2048, "2x scale mismatch");
            });
            test("frame-scale-int-overflow", () -> rejected(() -> FrameBuffer.physicalPixels(Integer.MAX_VALUE, 8000)));
            test("frame-large-open-fd-recovery", () -> {
                Path file = directory.resolve("large-open.shm"); Files.write(file, new byte[32]);
                long before = descriptors(); int rejected = 0;
                for (int i = 0; i < 64; i++) {
                    try (FrameBuffer frame = FrameBuffer.open(file, 65536, 65536, 65536, 65536, 1000)) {
                        throw new AssertionError("tiny file accepted as 16GiB mapping");
                    } catch (IllegalArgumentException | IOException expected) { rejected++; }
                }
                long after = descriptors(); log("INFO", "event=resource phase=large-open-before-gc fdBefore=%d fdAfter=%d", before, after);
                require(rejected == 64, "some oversized mappings were accepted");
                if (before < 0 || after < 0) throw new Unverified("FD metric unavailable on this platform");
                else require(after-before <= 2, "oversized map failure retained descriptors");
            });
            test("frame-create-overflow-preserves-file", () -> {
                Path file = directory.resolve("overflow-create.shm"); byte[] sentinel = {17, 29, 43}; Files.write(file, sentinel);
                rejected(() -> FrameBuffer.createFile(file, Integer.MAX_VALUE, Integer.MAX_VALUE));
                require(Arrays.equals(Files.readAllBytes(file), sentinel), "invalid creation truncated existing data");
            });
            test("frame-negative-create-preserves-file", () -> {
                Path file = directory.resolve("negative-create.shm"); byte[] sentinel = {17, 29, 43}; Files.write(file, sentinel);
                rejected(() -> FrameBuffer.createFile(file, -1, 2));
                require(Arrays.equals(Files.readAllBytes(file), sentinel), "negative dimensions truncated existing data");
            });
            test("frame-byte-poll-boundary", () -> {
                Path file = directory.resolve("byte-poll.shm"); FrameBuffer.createFile(file, 2, 2);
                ByteBuffer bytes = ByteBuffer.allocate(32).order(ByteOrder.nativeOrder());
                bytes.putInt(1).putInt(2).putInt(2).putInt(1).putInt(0xff112233).putInt(0xff445566).putInt(0xff778899).putInt(0xffaabbcc);
                Files.write(file, bytes.array());
                try (FrameBuffer frame = FrameBuffer.open(file, 2, 2, 2, 2, 1000)) {
                    rejected(() -> frame.poll(new byte[15]));
                    byte[] actual = new byte[16]; require(frame.poll(actual), "complete byte frame missing");
                    require(Arrays.equals(actual, Arrays.copyOfRange(bytes.array(), 16, 32)), "BGRA payload changed");
                    require(!frame.poll(actual), "unchanged byte frame copied twice");
                }
            });
            test("frame-direct-view-capacity", () -> {
                Path file = directory.resolve("direct.shm"); FrameBuffer.createFile(file, 2, 2);
                try (FrameBuffer frame = FrameBuffer.open(file, 2, 2, 2, 2, 1000)) {
                    var first = frame.directPixels(); require(first.isDirect() && first.capacity() == 4, "direct pixel extent mismatch");
                    first.position(3); require(frame.directPixels().position() == 0, "view cursor changed another caller's cursor");
                }
            });
            if (args.length == 1) test("frame-native-writer-handoff", () -> {
                try (FrameBuffer frame = FrameBuffer.open(Path.of(args[0]), 2, 2, 2, 2, 1000)) {
                    int[] pixels = new int[4]; require(frame.poll(pixels), "native writer frame was not visible to Java");
                    require(Arrays.equals(pixels, new int[]{0xff112233, 0xff445566, 0xff778899, 0xffaabbcc}), "native-to-Java payload mismatch");
                    require(!frame.poll(pixels), "native sequence consumed twice");
                }
            });
        } finally {
            try (var paths = Files.list(directory)) { for (Path file : paths.toList()) Files.deleteIfExists(file); }
            Files.delete(directory);
        }
        log("INFO", "event=summary passed=%d failed=%d unverified=%d", passed, failed, unverified);
        System.exit(failed > 0 ? 1 : unverified > 0 ? 2 : 0);
    }
}
