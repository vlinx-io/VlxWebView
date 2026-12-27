package io.vlinx.webview.os;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * Runtime environment inspection utilities: operating system, CPU architecture, and standard directories.
 * Pure Java implementation with no native engine dependency.
 *
 * <p>{@link #defaultChromiumDir()} returns the default runtime directory for the host process
 * (under which instance directories and caches reside).
 */
public final class Environment {

    private static String osName() {
        return System.getProperty("os.name", "");
    }

    private static String osVersion() {
        return System.getProperty("os.version", "");
    }

    private static String jvmArch() {
        return System.getProperty("os.arch", "");
    }

    /** Returns {@code true} if the OS name starts with {@code Windows}. */
    public static boolean isWindows() {
        return osName().startsWith("Windows");
    }

    /**
     * Returns {@code true} if running on 64-bit Windows (checked via the {@code ProgramFiles(x86)}
     * environment variable, regardless of JVM bitness).
     */
    public static boolean isWindows64() {
        return System.getenv("ProgramFiles(x86)") != null;
    }

    /** Returns {@code true} if the OS name starts with {@code Mac}. */
    public static boolean isMac() {
        return osName().startsWith("Mac");
    }

    /** Returns {@code true} if the OS name starts with {@code Linux}. */
    public static boolean isLinux() {
        return osName().startsWith("Linux");
    }

    /** Returns {@code true} if the JVM is 64-bit ({@code os.arch} is {@code amd64}, {@code x86_64}, or {@code aarch64}). */
    public static boolean is64Bit() {
        String arch = jvmArch();
        return arch.equals("amd64") || arch.equals("x86_64") || arch.equals("aarch64");
    }

    /** Returns {@code true} if the JVM is 32-bit x86 ({@code os.arch} is {@code x86} or {@code i386}). */
    public static boolean is32Bit() {
        String arch = jvmArch();
        return arch.equals("x86") || arch.equals("i386");
    }

    /** Returns {@code true} if the JVM runs on ARM ({@code os.arch} is {@code aarch64} or {@code arm}). */
    public static boolean isArm() {
        String arch = jvmArch();
        return arch.equals("aarch64") || arch.equals("arm");
    }

    /**
     * Returns {@code true} if this Mac uses Apple Silicon hardware. Queries the hardware directly
     * ({@code sysctl -n hw.optional.arm64}), so it also returns {@code true} for an {@code x86_64} JVM
     * running under Rosetta. Returns {@code false} if not on macOS or if {@code sysctl} cannot be executed.
     */
    public static boolean isAppleSilicon() {
        if (!isMac()) return false;
        Path sysctl = findCommand("sysctl");
        if (sysctl == null) {
            io.vlinx.webview.logging.Logger.warn("Couldn't find the `sysctl` utility.");
            return false;
        }
        try {
            Process process = new ProcessBuilder(sysctl.toString(), "-n", "hw.optional.arm64").redirectErrorStream(true).start();
            try (var reader = new java.io.BufferedReader(new java.io.InputStreamReader(process.getInputStream(), java.nio.charset.StandardCharsets.UTF_8))) {
                String line = reader.readLine();
                return line != null && line.trim().equals("1");
            }
        } catch (java.io.IOException e) {
            io.vlinx.webview.logging.Logger.warn("Failed to detect Mac architecture.", e);
            return false;
        }
    }

    /** Searches {@code PATH} and standard system directories for an executable command. */
    private static Path findCommand(String name) {
        java.util.List<String> dirs = new java.util.ArrayList<>(java.util.List.of(
                System.getenv().getOrDefault("PATH", "").split(java.io.File.pathSeparator)));
        dirs.addAll(java.util.List.of("/usr/sbin", "/sbin", "/usr/bin", "/bin"));
        for (String dir : dirs) {
            if (dir.isBlank()) continue;
            Path candidate = Path.of(dir, name);
            if (Files.isExecutable(candidate)) return candidate;
        }
        return null;
    }

    /** Returns {@code true} when running inside a GraalVM Native Image ({@code org.graalvm.nativeimage.imagecode} is {@code runtime}). */
    public static boolean isNativeImage() {
        return "runtime".equals(System.getProperty("org.graalvm.nativeimage.imagecode"));
    }

    /**
     * Returns the directory where the engine looks for Chromium (the host executable) when
     * {@code EngineOptions.chromiumDir} is not specified. When the {@code vlxwebview.host} system property
     * or {@code VLXWEBVIEW_HOST} environment variable is set, returns the directory containing that host
     * (on macOS, the directory containing {@code vlxhost.app}); otherwise returns
     * {@code VlxWebView/<version>} under {@link #userTempDir()}, matching JxBrowser's default extraction directory.
     */
    public static Path defaultChromiumDir() {
        Path host = io.vlinx.webview.BrowserOptions.defaultHostExecutable();
        if (host != null) {
            Path absolute = host.toAbsolutePath().normalize();
            // macOS: <dir>/vlxhost.app/Contents/MacOS/vlxhost
            if (isMac() && absolute.getNameCount() >= 4 && absolute.getParent().getParent().getParent().getFileName().toString().endsWith(".app")) {
                return absolute.getParent().getParent().getParent().getParent();
            }
            return absolute.getParent();
        }
        return userTempDir().resolve("VlxWebView").resolve(io.vlinx.webview.VersionInfo.version());
    }

    /**
     * Verifies that the operating system and Java runtime meet minimum requirements.
     * Supports Windows 10 and higher (including Windows Server 2016 and higher), macOS 12.0 and higher,
     * 64-bit Linux, and Java 17 and higher.
     *
     * @throws EnvironmentException if a requirement is not met, detailing which check failed
     */
    public static void checkEnvironment() {
        if (!isOsSupported()) {
            throw new EnvironmentException("Unsupported operating system. Supported OS: Windows 10 and higher, "
                    + "Windows Server 2016 and higher, macOS 12.0 and higher, Linux 64-bit. Current OS: "
                    + osName() + ", version: " + osVersion());
        }
        if (!isJreSupported()) {
            throw new EnvironmentException("Unsupported JRE version. Supported versions: JRE 17 and higher. Current version: "
                    + System.getProperty("java.version"));
        }
    }

    /** Returns {@code true} if both the operating system and Java runtime versions are supported. */
    public static boolean isSupported() {
        return isOsSupported() && isJreSupported();
    }

    private static boolean isOsSupported() {
        if (isWindows()) return compareVersion(osVersion(), "10.0") >= 0;
        if (isMac()) return compareVersion(osVersion(), "12.0") >= 0;
        return isLinux() && is64Bit();
    }

    private static boolean isJreSupported() {
        return Runtime.version().feature() >= 17;
    }

    /** Compares dot-separated numeric version strings; missing or non-numeric segments are treated as 0. */
    private static int compareVersion(String a, String b) {
        String[] x = a.split("\\."), y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length ? number(x[i]) : 0, q = i < y.length ? number(y[i]) : 0;
            if (p != q) return Integer.compare(p, q);
        }
        return 0;
    }

    private static int number(String part) {
        String digits = part.replaceAll("[^0-9].*$", "");
        return digits.isEmpty() ? 0 : Integer.parseInt(digits);
    }

    /** Logs the operating system, Java runtime, and VlxWebView version at INFO level for diagnostics. */
    public static void traceEnvironment() {
        if (!io.vlinx.webview.logging.Logger.isInfoEnabled()) return;
        io.vlinx.webview.logging.Logger.info("{0} {1}", osName(), osVersion());
        io.vlinx.webview.logging.Logger.info("Java {0} {1} ({2})", System.getProperty("java.version"),
                is64Bit() ? " 64-bit" : " 32-bit", jvmArch());
        Package pkg = Environment.class.getPackage();
        String version = pkg == null || pkg.getImplementationVersion() == null ? "development build" : pkg.getImplementationVersion();
        io.vlinx.webview.logging.Logger.info("VlxWebView version: {0}", version);
    }

    /**
     * Returns {@code %LOCALAPPDATA%} on Windows, or empty if unset.
     *
     * @throws IllegalStateException if the current OS is not Windows
     */
    public static Optional<Path> win32UserAppDataLocalDir() {
        if (!isWindows()) {
            throw new IllegalStateException("Unsupported operating system");
        }
        String value = System.getenv("LOCALAPPDATA");
        return value == null || value.isBlank() ? Optional.empty() : Optional.of(Path.of(value));
    }

    /** Returns the current user's system temporary directory ({@code java.io.tmpdir}), matching JxBrowser. */
    public static Path userTempDir() {
        return Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath().normalize();
    }

    public static Path userHomeDir() {
        return Path.of(System.getProperty("user.home"));
    }

    private Environment() {
    }
}
