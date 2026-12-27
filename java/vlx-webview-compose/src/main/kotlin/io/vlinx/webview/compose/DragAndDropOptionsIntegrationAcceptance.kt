package io.vlinx.webview.compose

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import io.vlinx.webview.Browser
import io.vlinx.webview.BrowserOptions
import io.vlinx.webview.EventModifiers
import io.vlinx.webview.MouseButton
import io.vlinx.webview.compose.dnd.DragAndDropOptions
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Verifies [BrowserViewState.dragAndDropOptions]: toggling `dragAndDropEnabled` while the view is
 * attached enables or disables in-page HTML5 drag-and-drop immediately, while changes made when
 * detached take effect on the next attachment. Runs headlessly inside an [ImageComposeScene] using
 * synthetic mouse input.
 */
private object DragAndDropOptionsChecks {
    private const val PAGE = "data:text/html,<body%20style=margin:0>" +
        "<div%20id=src%20draggable=true%20style=position:absolute;left:10px;top:10px;width:80px;height:40px;background:%23ccc>drag</div>" +
        "<div%20id=dst%20style=position:absolute;left:200px;top:10px;width:120px;height:80px;background:%239cf>drop</div>" +
        "<script>window.log=[];" +
        "src.addEventListener('dragstart',e=>{e.dataTransfer.setData('text/plain','hello');log.push('dragstart')});" +
        "dst.addEventListener('dragover',e=>e.preventDefault());" +
        "dst.addEventListener('drop',e=>{e.preventDefault();log.push('drop:'+e.dataTransfer.getData('text/plain'))});" +
        "src.addEventListener('dragend',e=>log.push('dragend'));</script>"

    private val uiQueue = ConcurrentLinkedQueue<() -> Unit>()
    @Volatile private var scene: ImageComposeScene? = null
    @Volatile private var finished = false
    private var checks = 0

    /** Executes [action] on the scene driver thread and awaits its result. */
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

    private fun log(browser: Browser): String =
        browser.mainFrame().orElseThrow().executeJavaScript<Any?>("log.join(',')").toString()

    private fun drag(browser: Browser): String {
        browser.navigation().loadUrlAndWait(PAGE)
        browser.sendMouseMove(40, 30, 0).get(5, TimeUnit.SECONDS)
        browser.sendMousePress(40, 30, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS)
        for (x in 50..250 step 20) {
            browser.sendMouseMove(x, 40, EventModifiers.LEFT_BUTTON_DOWN).get(5, TimeUnit.SECONDS)
            Thread.sleep(30)
        }
        browser.sendMouseMove(250, 50, EventModifiers.LEFT_BUTTON_DOWN).get(5, TimeUnit.SECONDS)
        Thread.sleep(100)
        browser.sendMouseRelease(250, 50, MouseButton.LEFT, 1, 0).get(5, TimeUnit.SECONDS)
        waitFor(3000) { log(browser).let { it.contains("dragend") || it.contains("drop") } }
        Thread.sleep(300)
        return log(browser)
    }

    private fun show(state: BrowserViewState) = ui {
        scene = ImageComposeScene(400, 200, Density(1f)) { BrowserView(state, Modifier.fillMaxSize()) }
    }

    private fun hide() = ui {
        scene?.close()
        scene = null
    }

    private fun run(browser: Browser) {
        val state = ui { BrowserViewState(browser) }
        check("defaults: both on (as 9.5.0)", ui { state.dragAndDropOptions } == DragAndDropOptions(true, true))
        show(state)
        Thread.sleep(500)
        check("the view keeps the browser at 400x200", waitFor(5000) { browser.frameBuffer().logicalWidth() == 400 })
        check("view attached, default options: the page drag drops", drag(browser).contains("drop:hello"))

        ui { state.dragAndDropOptions = DragAndDropOptions(dragAndDropEnabled = false) }
        Thread.sleep(200)
        val off = drag(browser)
        println("OBSERVED disabled: $off")
        check("set to dragAndDropEnabled=false while attached: read back, the page drag is cancelled",
            ui { state.dragAndDropOptions } == DragAndDropOptions(false, true) && !off.contains("drop:"))

        ui { state.dragAndDropOptions = DragAndDropOptions() }
        Thread.sleep(200)
        check("set back to the defaults: the page drag drops again", drag(browser).contains("drop:hello"))

        hide()
        ui { state.dragAndDropOptions = DragAndDropOptions(false, false) }
        check("set while not attached: no effect on the browser yet (the page drag still drops)", drag(browser).contains("drop:hello"))
        show(state)
        Thread.sleep(500)
        val reattached = drag(browser)
        println("OBSERVED set while detached, then attached: $reattached")
        check("set while not attached: takes effect when the view is attached again", !reattached.contains("drop:"))
        hide()
        ui { state.close() }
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
        // Dedicated scene thread: drain queued actions and step composition frames (tick handles resize negotiation and attachment).
        while (!finished) {
            while (true) uiQueue.poll()?.invoke() ?: break
            scene?.render(System.nanoTime())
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

fun main() = DragAndDropOptionsChecks.main()
