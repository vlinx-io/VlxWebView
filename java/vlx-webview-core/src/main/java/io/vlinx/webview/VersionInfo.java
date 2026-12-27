package io.vlinx.webview;

/**
 * Product version of the Java library and engine versions reported by a running host process.
 *
 * <p>{@link #version()} reads build-time metadata generated from the Maven project version without
 * launching a host process. {@code cef} and {@code chromium} hold live host information returned by
 * {@link Browser#versionInfo()}; they do not substitute for the Java library product version and do not
 * imply compatibility across mismatched host versions.
 *
 * @param cef      full CEF version string, e.g. {@code 151.3.24+g2384915+chromium-151.0.7922.174}
 * @param chromium Chromium version string, e.g. {@code 151.0.7922.174}
 */
public record VersionInfo(String cef, String chromium) {
    /** Returns the product version of the Java library matching the Maven project version used to build it. */
    public static String version() {
        try (var input = VersionInfo.class.getResourceAsStream("/vlx-webview-version.properties")) {
            if (input == null) throw new IllegalStateException("Product version metadata is missing from the Java library");
            var metadata = new java.util.Properties();
            metadata.load(input);
            String version = metadata.getProperty("product.version");
            if (version == null || version.isBlank() || version.contains("${")) {
                throw new IllegalStateException("Invalid product version metadata in the Java library");
            }
            return version;
        } catch (java.io.IOException exception) {
            throw new IllegalStateException("Failed to read product version metadata from the Java library", exception);
        }
    }

    /**
     * Returns the Chromium version bundled with the host (e.g. {@code 151.0.7922.174}) without launching
     * the host process, reading {@code engine-version.properties} generated alongside the host build
     * ({@code Contents/Resources} inside the macOS bundle, or next to the executable on other platforms).
     * Host resolution follows {@link BrowserOptions#defaultHostExecutable()}.
     *
     * @throws IllegalStateException if no host is configured or no version metadata file is found
     */
    public static String chromiumVersion() {
        java.nio.file.Path host = BrowserOptions.defaultHostExecutable();
        if (host == null) {
            // When distributed via a platform binaries JAR before extraction, read the version from the JAR descriptor.
            java.util.Properties bundled = ChromiumBinaries.bundled();
            String version = bundled == null ? null : bundled.getProperty("chromium");
            if (version != null && !version.isBlank()) return version.strip();
            throw new IllegalStateException("no host executable configured (system property vlxwebview.host or VLXWEBVIEW_HOST)"
                    + " and no binaries jar on the classpath");
        }
        java.nio.file.Path dir = host.toAbsolutePath().getParent();
        for (java.nio.file.Path candidate : java.util.List.of(dir.resolveSibling("Resources").resolve(ENGINE_VERSION_FILE),
                dir.resolve(ENGINE_VERSION_FILE))) {
            if (!java.nio.file.Files.isRegularFile(candidate)) continue;
            try (var input = java.nio.file.Files.newInputStream(candidate)) {
                var metadata = new java.util.Properties();
                metadata.load(input);
                String version = metadata.getProperty("chromium");
                if (version != null && !version.isBlank()) return version.strip();
            } catch (java.io.IOException exception) {
                throw new IllegalStateException("cannot read " + candidate, exception);
            }
        }
        throw new IllegalStateException("no " + ENGINE_VERSION_FILE + " next to the host " + host);
    }

    private static final String ENGINE_VERSION_FILE = "engine-version.properties";
}
