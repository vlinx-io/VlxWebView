package io.vlinx.webview;

import io.vlinx.webview.os.Environment;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.Properties;
import java.util.zip.GZIPInputStream;

/**
 * Delivers native Chromium host binaries to a target directory. Corresponds to
 * {@code com.teamdev.jxbrowser.engine.ChromiumBinaries}.
 *
 * <p>The native host is distributed in platform-specific binary JARs
 * ({@code io.vlinx.webview:vlx-webview-mac-arm}, {@code -win64}, {@code -linux64}) containing a
 * {@code host.tar.gz} archive. {@link Engine#newInstance} automatically extracts binaries into
 * {@link Environment#defaultChromiumDir()} when neither {@code chromiumDir} nor {@code vlxwebview.host}
 * is specified; use the methods here to pre-extract binaries ahead of startup or supply a custom
 * {@link BinariesDelivery}.
 *
 * <p>Extraction is a no-op if the target directory already contains matching binaries (verified via
 * SHA-256 marker). Archives are unpacked into a sibling staging directory, verified by checksum, moved
 * into place, and finalized by writing the completion marker; concurrent processes coordinate via a file lock.
 */
public final class ChromiumBinaries {

    /** Extraction completion marker file storing the archive's SHA-256 digest. */
    static final String MARKER = ".vlx-webview-binaries";

    private ChromiumBinaries() {
    }

    /** Extracts the platform binary JAR from the classpath into {@link Environment#defaultChromiumDir()}. */
    public static void deliverToDefaultDirectory() {
        deliverTo(Environment.defaultChromiumDir());
    }

    /** Delivers binaries into {@link Environment#defaultChromiumDir()} using {@code delivery} if not already present. */
    public static void deliverToDefaultDirectory(BinariesDelivery delivery) {
        deliverTo(Environment.defaultChromiumDir(), delivery);
    }

    /** Extracts the platform binary JAR from the classpath into {@code chromiumDir}. */
    public static void deliverTo(Path chromiumDir) {
        Objects.requireNonNull(chromiumDir, "chromiumDir");
        extract(chromiumDir.toAbsolutePath().normalize());
    }

    /**
     * Delivers binaries into {@code chromiumDir} using {@code delivery} if the host executable is not
     * already present; throws {@link ChromiumBinariesDeliveryException} if the host is still missing afterward.
     */
    public static void deliverTo(Path chromiumDir, BinariesDelivery delivery) {
        Objects.requireNonNull(chromiumDir, "chromiumDir");
        Objects.requireNonNull(delivery, "delivery");
        Path dir = chromiumDir.toAbsolutePath().normalize();
        if (Files.isRegularFile(EngineOptions.hostIn(dir))) return;
        try {
            Files.createDirectories(dir);
            delivery.deliverTo(dir);
        } catch (ChromiumBinariesDeliveryException e) {
            throw e;
        } catch (IOException e) {
            throw new ChromiumBinariesDeliveryException("Failed to create directory: " + dir, e);
        } catch (RuntimeException e) {
            throw new ChromiumBinariesDeliveryException("Custom binaries delivery failed: " + e.getMessage(), e);
        }
        if (!Files.isRegularFile(EngineOptions.hostIn(dir))) {
            throw new ChromiumBinariesDeliveryException("Host executable still missing after delivery: " + EngineOptions.hostIn(dir));
        }
    }

    /**
     * Shared host executable resolution entry point for both {@link Engine} and standalone {@link Browser}.
     * When {@code chromiumDir} is provided, looks there (extracting the classpath binary JAR into it if absent);
     * otherwise checks {@code vlxwebview.host} / {@code VLXWEBVIEW_HOST} first, then extracts any bundled
     * classpath binary JAR into {@link Environment#defaultChromiumDir()}. Returns {@code null} if none are
     * available so callers can throw {@link MissingDependencyException}.
     */
    static Path resolveHost(Path chromiumDir) {
        if (chromiumDir != null) {
            Path dir = chromiumDir.toAbsolutePath().normalize();
            Path host = EngineOptions.hostIn(dir);
            if (!Files.isRegularFile(host) && bundled() != null) extract(dir);
            return host;
        }
        Path explicit = BrowserOptions.defaultHostExecutable();
        if (explicit != null) return explicit;
        if (bundled() == null) return null;
        Path dir = Environment.defaultChromiumDir();
        extract(dir);
        return EngineOptions.hostIn(dir);
    }

    /** Platform identifier matching the resource directory name inside platform binary JARs. */
    static String platform() {
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        String cpu = arch.equals("aarch64") || arch.equals("arm64") ? "arm64" : "x64";
        if (Environment.isMac()) return "mac-" + cpu;
        if (Environment.isWindows()) return "windows-" + cpu;
        return "linux-" + cpu;
    }

    private static String resourceBase() {
        return "io/vlinx/webview/native/" + platform() + "/";
    }

    /** Metadata descriptor from the platform binary JAR on the classpath, or {@code null} if absent. */
    static Properties bundled() {
        try (InputStream in = open(resourceBase() + "host.properties")) {
            if (in == null) return null;
            Properties props = new Properties();
            props.load(new java.io.InputStreamReader(in, StandardCharsets.UTF_8));
            return props;
        } catch (IOException e) {
            throw new ChromiumBinariesDeliveryException("Failed to read host.properties from binary JAR", e);
        }
    }

    private static InputStream open(String resource) {
        ClassLoader own = ChromiumBinaries.class.getClassLoader();
        InputStream in = own == null ? null : own.getResourceAsStream(resource);
        if (in == null) {
            ClassLoader context = Thread.currentThread().getContextClassLoader();
            if (context != null && context != own) in = context.getResourceAsStream(resource);
        }
        return in;
    }

    // FileLock serializes across OS processes; synchronized serializes threads in the same JVM to avoid OverlappingFileLockException.
    private static synchronized void extract(Path dir) {
        Properties props = bundled();
        if (props == null) {
            throw new ChromiumBinariesDeliveryException("No binary JAR for current platform (" + platform() + ") on the classpath: "
                    + "add io.vlinx.webview:vlx-webview-" + artifactSuffix() + " to dependencies, or specify an existing host directory via EngineOptions.chromiumDir");
        }
        String sha256 = props.getProperty("archive.sha256", "");
        if (isReady(dir, sha256)) return;
        try {
            Files.createDirectories(dir.getParent());
            Path lockFile = dir.resolveSibling(dir.getFileName() + ".lock");
            try (FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 FileLock ignored = channel.lock()) {
                if (isReady(dir, sha256)) return;
                Path staging = dir.resolveSibling(dir.getFileName() + ".tmp-" + ProcessHandle.current().pid());
                deleteTree(staging);
                Files.createDirectories(staging);
                try {
                    unpack(staging, sha256);
                    Files.createDirectories(dir);
                    try (var entries = Files.list(staging)) {
                        for (Path entry : (Iterable<Path>) entries::iterator) {
                            Path target = dir.resolve(entry.getFileName().toString());
                            deleteTree(target);
                            Files.move(entry, target);
                        }
                    }
                    // Write the marker last so its presence guarantees the complete file tree is in place.
                    Files.writeString(dir.resolve(MARKER), sha256 + "\n");
                } finally {
                    deleteTree(staging);
                }
            }
        } catch (IOException e) {
            throw new ChromiumBinariesDeliveryException("Failed to extract host binaries to " + dir + ": " + e.getMessage(), e);
        }
    }

    /** Returns {@code true} if the directory already holds either a matching extracted archive or a manually placed host without a marker. */
    private static boolean isReady(Path dir, String sha256) {
        if (!Files.isRegularFile(EngineOptions.hostIn(dir))) return false;
        Path marker = dir.resolve(MARKER);
        if (!Files.exists(marker)) return true;
        try {
            return Files.readString(marker).trim().equals(sha256);
        } catch (IOException e) {
            return false;
        }
    }

    private static void unpack(Path target, String expectedSha256) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        try (InputStream raw = open(resourceBase() + "host.tar.gz")) {
            if (raw == null) throw new IOException("Missing host.tar.gz in binary JAR");
            DigestInputStream hashed = new DigestInputStream(raw, digest);
            TarReader.extract(new GZIPInputStream(hashed, 1 << 16), target);
            // Drain any trailing bytes after the gzip trailer so the full stream is included in the SHA-256 digest.
            hashed.transferTo(java.io.OutputStream.nullOutputStream());
        }
        String actual = HexFormat.of().formatHex(digest.digest());
        if (!actual.equalsIgnoreCase(expectedSha256)) {
            throw new IOException("Archive SHA-256 checksum mismatch: expected " + expectedSha256 + ", got " + actual);
        }
    }

    private static String artifactSuffix() {
        String platform = platform();
        if (platform.startsWith("mac-")) return platform.equals("mac-arm64") ? "mac-arm" : "mac";
        if (platform.startsWith("windows-")) return platform.equals("windows-arm64") ? "win64-arm" : "win64";
        return platform.equals("linux-arm64") ? "linux64-arm" : "linux64";
    }

    static void deleteTree(Path path) throws IOException {
        if (!Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return;
        if (Files.isDirectory(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            try (var children = Files.list(path)) {
                for (Path child : (Iterable<Path>) children::iterator) deleteTree(child);
            }
        }
        Files.delete(path);
    }
}
