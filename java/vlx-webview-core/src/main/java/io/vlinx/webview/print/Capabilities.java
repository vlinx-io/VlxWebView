package io.vlinx.webview.print;

import java.util.Set;

/**
 * Capabilities supported by a system printer: collation, maximum copy count, duplex modes, paper sizes,
 * and color models. Obtained via {@link SystemPrintQueue#capabilities()} by querying the OS printing subsystem
 * ({@code lpoptions -l} via CUPS on macOS and Linux, or {@code Get-PrintConfiguration} via PowerShell on Windows),
 * independent of the browser engine.
 *
 * @param canCollate  whether collated printing is supported
 * @param maxCopies   maximum number of copies supported (defaults to {@code 999} if unreported by the OS)
 * @param duplexModes supported duplex modes
 * @param paperSizes  supported standard paper sizes recognized in {@link PaperSize#values()} (unrecognized sizes are skipped)
 * @param colorModels supported color models (color, grayscale, etc.)
 */
public record Capabilities(boolean canCollate,
                           int maxCopies,
                           Set<DuplexMode> duplexModes,
                           Set<PaperSize> paperSizes,
                           Set<ColorModel> colorModels) {

    public Capabilities {
        duplexModes = Set.copyOf(duplexModes);
        paperSizes = Set.copyOf(paperSizes);
        colorModels = Set.copyOf(colorModels);
    }
}
