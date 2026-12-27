package io.vlinx.webview.swt.demo;

import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Monitor;
import org.eclipse.swt.widgets.Shell;

/**
 * Places SWT demo and acceptance windows on a secondary monitor when available.
 *
 * <p>Unlike Swing's {@code demo.DemoScreen} (which queries AWT {@code GraphicsEnvironment}), SWT
 * runs with {@code -XstartOnFirstThread} on macOS where initializing the AWT windowing toolkit is
 * unsafe; this helper uses SWT's own {@link Monitor} API directly.
 */
final class SwtScreen {

    private SwtScreen() {
    }

    /** Returns the first non-primary monitor, or the primary monitor in a single-display setup. */
    static Monitor secondary(Display display) {
        Monitor primary = display.getPrimaryMonitor();
        for (Monitor monitor : display.getMonitors()) {
            if (!monitor.equals(primary)) {
                return monitor;
            }
        }
        return primary;
    }

    /**
     * Centers the shell on the secondary monitor (must be called before {@code shell.open()} to
     * avoid briefly flashing on the primary screen).
     */
    static void place(Shell shell, int width, int height) {
        Monitor target = secondary(shell.getDisplay());
        // Each monitor has its own virtual-desktop coordinate offset.
        Rectangle bounds = target.getClientArea();
        shell.setBounds(bounds.x + Math.max(0, (bounds.width - width) / 2),
                bounds.y + Math.max(0, (bounds.height - height) / 2), width, height);
        System.out.printf("Window placed on %s monitor %s at %.2fx scale%n",
                target.equals(shell.getDisplay().getPrimaryMonitor()) ? "primary (no secondary found)" : "secondary",
                bounds, target.getZoom() / 100.0);
    }
}
