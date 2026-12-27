package io.vlinx.webview.demo;

import javax.swing.JFrame;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;

/**
 * Places demo and acceptance windows on a secondary display when available.
 *
 * <p>Demo and acceptance suites open real windows, resize them repeatedly, and occasionally test
 * display scale changes. Placing them on a secondary display avoids obscuring active editor or
 * terminal windows on the primary screen, falling back to the primary screen only on single-monitor setups.
 *
 * <p>To target a specific display, set {@code -Dvlxwebview.screen=<screen-id>} matching
 * {@code GraphicsDevice.getIDstring()} (for example, {@code Display 1}).
 */
final class DemoScreen {

    private DemoScreen() {
    }

    /**
     * Moves and centers the window on the chosen secondary (or fallback primary) display.
     *
     * <p>Call before {@code setVisible(true)} so the window does not briefly flash on the primary screen.
     * Avoid {@code setLocationRelativeTo(null)}, which centers on the primary display.
     */
    static void place(JFrame window) {
        GraphicsDevice target = chooseDevice();
        if (target == null) {
            return;
        }
        // In multi-monitor virtual coordinate space, secondary displays have non-zero bounds.x / bounds.y offsets.
        Rectangle bounds = target.getDefaultConfiguration().getBounds();
        window.setLocation(bounds.x + Math.max(0, (bounds.width - window.getWidth()) / 2),
                bounds.y + Math.max(0, (bounds.height - window.getHeight()) / 2));
    }

    private static GraphicsDevice chooseDevice() {
        GraphicsEnvironment environment = GraphicsEnvironment.getLocalGraphicsEnvironment();
        GraphicsDevice main = environment.getDefaultScreenDevice();
        String want = System.getProperty("vlxwebview.screen");
        GraphicsDevice secondary = null;
        for (GraphicsDevice device : environment.getScreenDevices()) {
            if (want != null && device.getIDstring().equals(want)) {
                return device;
            }
            if (secondary == null && device != main) {
                secondary = device;
            }
        }
        if (want != null && !want.isBlank()) {
            System.out.println("Screen " + want + " not found; falling back to secondary screen");
        }
        return secondary != null ? secondary : main;
    }

    static void printScreens() {
        GraphicsEnvironment environment = GraphicsEnvironment.getLocalGraphicsEnvironment();
        GraphicsDevice main = environment.getDefaultScreenDevice();
        GraphicsDevice chosen = chooseDevice();
        for (GraphicsDevice device : environment.getScreenDevices()) {
            var configuration = device.getDefaultConfiguration();
            System.out.printf("Screen %s %s scale %.2fx%s%s%n", device.getIDstring(),
                    configuration.getBounds(), configuration.getDefaultTransform().getScaleX(),
                    device == main ? " (primary)" : "", device == chosen ? " <= target window display" : "");
        }
    }
}
