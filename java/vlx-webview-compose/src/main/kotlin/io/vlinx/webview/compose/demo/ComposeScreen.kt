package io.vlinx.webview.compose.demo

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import java.awt.GraphicsDevice
import java.awt.GraphicsEnvironment

/**
 * Places Compose demo and acceptance windows on a secondary display when available.
 *
 * Compose Desktop windows are backed by AWT windows, so screen selection uses AWT's
 * `GraphicsEnvironment`, matching `demo.DemoScreen` in the Swing module.
 */
internal object ComposeScreen {

    /** Returns the first non-primary display, or the primary display in a single-monitor setup. */
    fun secondary(): GraphicsDevice {
        val environment = GraphicsEnvironment.getLocalGraphicsEnvironment()
        val main = environment.defaultScreenDevice
        return environment.screenDevices.firstOrNull { it != main } ?: main
    }

    /** Display scale factor of the target screen (e.g., 2.0 on Retina), used at launch to avoid an immediate resize negotiation. */
    fun scale(): Double = secondary().defaultConfiguration.defaultTransform.scaleX

    /**
     * Computes the window position centered on the target display.
     *
     * In a multi-monitor virtual coordinate space, secondary displays have a non-zero origin,
     * so `bounds.x` and `bounds.y` must be used as the base offset to keep the window on-screen.
     */
    fun centeredOn(size: DpSize): WindowPosition {
        val bounds = secondary().defaultConfiguration.bounds
        val target = secondary()
        val main = GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice
        println(
            "Opening window on %s display %s, scale %.2fx".format(
                if (target == main) "primary (no secondary display)" else "secondary", bounds, scale(),
            ),
        )
        val x = bounds.x + maxOf(0, ((bounds.width - size.width.value) / 2).toInt())
        val y = bounds.y + maxOf(0, ((bounds.height - size.height.value) / 2).toInt())
        return WindowPosition(x.dp, y.dp)
    }
}
