package io.vlinx.webview.compose

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import io.vlinx.webview.Browser
import io.vlinx.webview.BrowserOptions
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Verifies [BrowserViewState.close]: a [Browser] can have only one active [BrowserViewState] at a
 * time (creating a second throws [IllegalStateException]); after closing the state, the [Browser]
 * stays alive and can be bound to a new state; and closing a state while a `confirm()` dialog is
 * pending cancels the dialog (returning `false` to JavaScript). Runs headlessly in an
 * [ImageComposeScene] with frame rendering paused while `confirm()` is pending so no modal window
 * is opened.
 */
private object ViewStateCloseChecks {
    private val uiQueue = ConcurrentLinkedQueue<() -> Unit>()
    @Volatile private var scene: ImageComposeScene? = null
    @Volatile private var rendering = true
    @Volatile private var finished = false
    private var checks = 0

    private fun <T> ui(action: () -> T): T {
        val result = CompletableFuture<T>()
        uiQueue.add {
            try { result.complete(action()) } catch (error: Throwable) { result.completeExceptionally(error) }
        }
        return result.get(10, TimeUnit.SECONDS)
    }

    private fun check(name: String, accepted: Boolean) {
        if (!accepted) throw AssertionError(name)
        println("PASS $name")
        checks++
    }

    private fun waitFor(millis: Long, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + millis
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(50)
        }
        return condition()
    }

    private fun js(browser: Browser, code: String): String =
        browser.mainFrame().orElseThrow().executeJavaScript<Any?>(code).toString()

    private fun show(state: BrowserViewState) = ui {
        scene = ImageComposeScene(400, 200, Density(1f)) { BrowserView(state, Modifier.fillMaxSize()) }
    }

    private fun hide() = ui {
        scene?.close()
        scene = null
    }

    private fun failure(action: () -> Unit): String = try {
        action()
        "none"
    } catch (error: Exception) {
        error.javaClass.name + ": " + error.message
    }

    private fun run(browser: Browser) {
        val first = ui { BrowserViewState(browser) }
        show(first)
        check("the view keeps the browser at 400x200", waitFor(5000) { browser.frameBuffer().logicalWidth() == 400 })
        ui { first.defaultHandlersReady() }.get(10, TimeUnit.SECONDS)

        val second = ui { failure { BrowserViewState(browser) } }
        println("OBSERVED second state: $second")
        check("a second state for the same browser: IllegalStateException with the 9.5.0 text", second ==
            "java.lang.IllegalStateException: The `Browser` instance is already used by another state instance.  " +
            "Use another browser instance or close the state that is using this one.")

        browser.navigation().loadUrlAndWait("data:text/html,<p>close")
        rendering = false   // Pause scene rendering so the queued default dialog window is not materialized
        js(browser, "window.answer='waiting';setTimeout(()=>{window.answer=String(confirm('leave?'))},0);'ok'")
        // While blocked inside confirm(), the main frame cannot evaluate JS; wait briefly, then close the state.
        Thread.sleep(1000)
        ui { first.close() }
        check("close(): the pending confirm ends as cancel, the page gets false",
            waitFor(5000) { runCatching { js(browser, "window.answer") }.getOrDefault("") == "false" })
        hide()
        rendering = true

        check("after close the browser is alive and runs scripts", browser.isAlive && js(browser, "String(1+1)") == "2")
        val reused = ui { runCatching { BrowserViewState(browser) } }
        check("after close a new state for the same browser can be created", reused.isSuccess)
        show(reused.getOrThrow())
        browser.navigation().loadUrlAndWait("data:text/html,<body style=margin:0;background:rgb(0,128,255)>")
        check("the new state's view shows the browser's frames",
            waitFor(5000) { ui { scene?.render(System.nanoTime())?.let { pixel(it) } } == 0xFF0080FF.toInt() })
        hide()
    }

    private fun pixel(image: org.jetbrains.skia.Image): Int {
        val bitmap = org.jetbrains.skia.Bitmap.makeFromImage(image)
        return bitmap.getColor(200, 100)
    }

    fun main() {
        val browser = Browser.launch(
            BrowserOptions.builder().hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 200).build()
        )
        val done = CompletableFuture<Unit>()
        Thread({
            try { run(browser); done.complete(Unit) } catch (error: Throwable) { done.completeExceptionally(error) }
            finally { finished = true }
        }, "test").start()
        while (!finished) {
            while (true) uiQueue.poll()?.invoke() ?: break
            if (rendering) scene?.render(System.nanoTime())
            Thread.sleep(16)
        }
        while (true) uiQueue.poll()?.invoke() ?: break
        scene?.close()
        browser.close()
        try {
            done.get()
        } catch (error: java.util.concurrent.ExecutionException) {
            error.cause?.printStackTrace()
            exitProcess(1)
        }
        println("RESULT passed=$checks failed=0")
        exitProcess(0)
    }
}

fun main() = ViewStateCloseChecks.main()
