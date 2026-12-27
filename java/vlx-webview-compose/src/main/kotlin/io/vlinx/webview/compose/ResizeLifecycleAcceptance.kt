package io.vlinx.webview.compose

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposePanel
import androidx.compose.ui.unit.dp
import io.vlinx.webview.Browser
import io.vlinx.webview.BrowserOptions
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.swing.JFrame
import javax.swing.SwingUtilities
import kotlin.system.exitProcess

/** Verifies real Compose composition lifecycle and controlled async resize responses without testing physical DPI changes. */
private object ResizeLifecycleChecks {
    private data class Request(val width: Int, val height: Int, val reply: CompletableFuture<Void>)
    private val requests = mutableListOf<Request>()
    private lateinit var state: BrowserViewState
    private lateinit var window: JFrame
    private var width by mutableStateOf(500)
    private var height by mutableStateOf(350)
    private var showing by mutableStateOf(true)
    @Volatile private var compositionShowing = false
    private var checks = 0
    private var failures = 0

    private fun <T> ui(action: () -> T): T {
        val result = CompletableFuture<T>()
        SwingUtilities.invokeLater {
            try { result.complete(action()) }
            catch (error: Throwable) { result.completeExceptionally(error) }
        }
        return result.get(5, TimeUnit.SECONDS)
    }

    private fun check(name: String, accepted: Boolean) {
        checks++
        if (!accepted) failures++
        println((if (accepted) "PASS " else "FAIL ") + name)
        if (!accepted) throw AssertionError(name)
    }

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!ui(condition)) {
            if (System.nanoTime() >= deadline) throw AssertionError("Timed out waiting for resize request")
            Thread.sleep(20)
        }
    }

    private fun resize(newWidth: Int, newHeight: Int): Request {
        val count = ui { requests.size }
        ui { width = newWidth; height = newHeight }
        await { requests.size > count }
        return ui { requests.last() }
    }

    private fun unchangedAfter(count: Int, failureCount: Long): Boolean {
        Thread.sleep(300)
        return ui { requests.size == count && state.negotiationFailures == failureCount }
    }

    private fun runChecks(browser: Browser) {
        val oldA = resize(610, 390)
        check("Component size change triggers async resize request", oldA.width == 610 && oldA.height == 390)
        val oldB = resize(620, 400)
        val currentA = resize(610, 390)
        check("Returning to previous dimensions issues a distinct request", currentA !== oldA && currentA.width == oldA.width)
        var count = ui { requests.size }
        var failureCount = ui { state.negotiationFailures }
        oldA.reply.completeExceptionally(IllegalStateException("Stale A response"))
        check("Stale failure with matching size does not clobber current request", unchangedAfter(count, failureCount))
        oldB.reply.completeExceptionally(IllegalStateException("Stale B response"))
        check("Stale failure with different size does not clobber current request", unchangedAfter(count, failureCount))
        val beforeRetry = count
        currentA.reply.completeExceptionally(IllegalStateException("Current request failed"))
        await { requests.size == beforeRetry + 1 }
        val retry = ui { requests.last() }
        check("Current request failure schedules a retry", ui { state.negotiationFailures == failureCount + 1 }
                && retry.width == currentA.width && retry.height == currentA.height)
        retry.reply.complete(null)

        val detached = resize(630, 410)
        count = ui { requests.size }
        failureCount = ui { state.negotiationFailures }
        ui { showing = false }
        await { !compositionShowing }
        detached.reply.completeExceptionally(IllegalStateException("Late failure after detach"))
        check("Late failure after detachment does not resume negotiation", unchangedAfter(count, failureCount))
        val beforeAttach = count
        ui { showing = true }
        await { requests.size > beforeAttach }
        val attached = ui { requests.last() }
        check("Re-attaching renegotiates the same dimensions", attached.width == detached.width && attached.height == detached.height)
        attached.reply.complete(null)

        val closing = resize(640, 420)
        count = ui { requests.size }
        failureCount = ui { state.negotiationFailures }
        ui { state.close(); showing = false }
        closing.reply.completeExceptionally(IllegalStateException("Late failure after close"))
        check("Close suppresses retries while leaving caller Browser alive", unchangedAfter(count, failureCount) && browser.isAlive)
    }

    fun run(): Nothing {
        var browser: Browser? = null
        try {
            val current = Browser.launch(BrowserOptions.builder().url("about:blank").size(500, 350).build())
            browser = current
            val ready = CompletableFuture<Void>()
            ui {
                state = BrowserViewState(current) { width, height, _ ->
                    CompletableFuture<Void>().also { requests.add(Request(width, height, it)) }
                }
                val panel = ComposePanel()
                window = JFrame("VlxWebView Compose Resize Lifecycle")
                window.contentPane = panel
                window.setSize(900, 650)
                val devices = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices
                val device = if (devices.size > 1) devices[1] else devices[0]
                val bounds = device.defaultConfiguration.bounds
                window.setLocation(bounds.x + 60, bounds.y + 60)
                panel.setContent {
                    if (showing) BrowserView(state, Modifier.size(width.dp, height.dp))
                    SideEffect { compositionShowing = showing; ready.complete(null) }
                }
                window.isVisible = true
            }
            ready.get(10, TimeUnit.SECONDS)
            Thread.sleep(300)
            runChecks(current)
        } catch (error: Throwable) {
            failures++
            error.printStackTrace(System.err)
        } finally {
            try {
                ui {
                    if (::state.isInitialized) state.close()
                    if (::window.isInitialized) window.dispose()
                    requests.forEach { it.reply.complete(null) }
                }
            } catch (error: Throwable) { failures++; error.printStackTrace(System.err) }
            browser?.close()
        }
        println("CHECKS=$checks FAILURES=$failures")
        exitProcess(if (failures == 0 && checks == 8) 0 else 1)
    }
}

fun main() { ResizeLifecycleChecks.run() }
