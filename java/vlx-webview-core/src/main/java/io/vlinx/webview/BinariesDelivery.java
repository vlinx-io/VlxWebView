package io.vlinx.webview;

import java.nio.file.Path;

/**
 * Custom delivery strategy for provisioning native host binaries (for example, downloading them from a custom server).
 * Invoked by {@link ChromiumBinaries#deliverTo(Path, BinariesDelivery)} when the target directory does not yet contain
 * a host installation. Implementations must populate the given directory with the complete host bundle
 * ({@code vlxhost.app} on macOS, {@code vlxhost.exe} and companion files on Windows, or {@code vlxhost} and companion
 * files on Linux).
 */
@FunctionalInterface
public interface BinariesDelivery {

    void deliverTo(Path chromiumDir);
}
