@file:Suppress("DEPRECATION")

package io.vlinx.webview.compose.demo

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.text.input.CommitTextCommand
import androidx.compose.ui.text.input.EditCommand
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.ImeOptions
import androidx.compose.ui.text.input.PlatformTextInputService
import androidx.compose.ui.text.input.SetComposingTextCommand
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TextInputService
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import io.vlinx.webview.Browser
import io.vlinx.webview.BrowserEvent
import io.vlinx.webview.BrowserOptions
import io.vlinx.webview.compose.BrowserView
import io.vlinx.webview.compose.BrowserViewState
import io.vlinx.webview.compose.ComposeIme
import io.vlinx.webview.compose.rememberBrowserViewState
import io.vlinx.webview.demo.FrameChecks
import io.vlinx.webview.demo.UiTestPage
import java.awt.Component
import java.awt.EventQueue
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.SwingUtilities
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.system.exitProcess

/**
 * Acceptance test suite for the Compose Desktop BrowserView component, verifying rendering,
 * mouse navigation and scrolling, keyboard input, HiDPI scaling and resizing, multi-button events,
 * IME session isolation, and composition lifecycle.
 *
 * ```
 * java -cp <core>:<compose-module>:<compose-jars> \
 *      -Dvlxwebview.host=<path-to-vlxhost> \
 *      io.vlinx.webview.compose.demo.ComposeAcceptanceKt
 * ```
 *
 * Opens the test window on a secondary display when available and saves diagnostic screenshots
 * under ~/Temp/vlx-webview-compose-acceptance/. Exits with code 0 if all checks pass, or 1 on failure.
 *
 * Mouse and keyboard checks use **synthetic AWT events** rather than OS-level event injection,
 * which requires Accessibility permissions on macOS. Because Compose Desktop windows are backed
 * by AWT and receive user input from AWT components, dispatching synthetic AWT events directly
 * to the deepest component in the window exercises the same input path as real user interaction.
 * **All assertions inspect live page state**: URL/title transitions, input field values, and scroll offsets.
 */
private val WINDOW_SIZE = DpSize(900.dp, 640.dp)
private val OUTPUT_DIR: Path =
    Path.of(System.getProperty("user.home"), "Temp", "vlx-webview-compose-acceptance")

private val failures = mutableListOf<String>()
private var checks = 0
private lateinit var browser: Browser
private lateinit var state: BrowserViewState
private var showBrowser by mutableStateOf(true)
private var showScopedBrowser by mutableStateOf(false)

/** Available once the Compose window is mounted; the acceptance worker thread awaits it. */
private val windowReady = CompletableFuture<ComposeWindow>()
private val closing = AtomicBoolean()

fun main() {
    val host = BrowserOptions.defaultHostExecutable()
    if (host == null) {
        System.err.println("Host executable not found; specify via -Dvlxwebview.host=<path>")
        exitProcess(2)
    }
    val page = UiTestPage.write(OUTPUT_DIR)

    val loaded = CompletableFuture<Void>()
    browser = Browser.launch(
        BrowserOptions.builder()
            .hostExecutable(host)
            .url(page.toUri().toString())
            .size(WINDOW_SIZE.width.value.toInt(), WINDOW_SIZE.height.value.toInt())
            .deviceScaleFactor(ComposeScreen.scale())
            .listener { event ->
                if (event is BrowserEvent.LoadFinished) {
                    loaded.complete(null)
                }
            }
            .build(),
    )
    // Acceptance checks send events, wait briefly, and inspect live page state; run them off the UI thread
    // to avoid blocking rendering, marshaling back to the AWT event queue only when touching UI state.
    thread(name = "compose-acceptance", isDaemon = false) {
        var code = 0
        var lifecycleProbe: BrowserViewState? = null
        try {
            windowReady.get(60, TimeUnit.SECONDS)
            loaded.get(30, TimeUnit.SECONDS)
            onEventQueue {
                var duplicateRejected = false
                try { BrowserViewState(browser).close() }
                catch (expected: IllegalStateException) { duplicateRejected = true }
                check("Duplicate BrowserViewState for the same Browser is rejected", duplicateRejected)
            }
            runChecks()
            runMultiButtonChecks()
            runImeSessionChecks()
            runCompositionChecks()
            val unattached = onEventQueue {
                state.close()
                val replacement = BrowserViewState(browser)
                check("BrowserViewState can be recreated after closing the previous state", !replacement.isClosed)
                replacement.close()
                BrowserViewState(browser).also { lifecycleProbe = it }
            }
            browser.close()
            val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (!unattached.isClosed && System.nanoTime() < until) Thread.sleep(10)
            check("Closing Browser first cleans up unattached BrowserViewState", unattached.isClosed)
            onEventQueue { unattached.close() }
        } catch (t: Throwable) {
            t.printStackTrace()
            failures.add("Acceptance run threw an unexpected exception: $t")
        }
        try { onEventQueue { lifecycleProbe?.close(); state.close() } }
        catch (error: Throwable) { error.printStackTrace(); failures.add("Failed to release Compose state: $error") }
        try { browser.close() }
        catch (error: Throwable) { error.printStackTrace(); failures.add("Failed to close Browser: $error") }
        println()
        if (failures.isEmpty()) {
            println("All checks passed")
        } else {
            println("Failed ${failures.size} check(s):")
            failures.forEach { println("  $it") }
            code = 1
        }
        println("CHECKS=$checks FAILURES=${failures.size}")
        exitProcess(code)
    }

    application {
        Window(
            onCloseRequest = {
                if (closing.compareAndSet(false, true)) {
                    state.close()
                    thread(name = "compose-acceptance-close") {
                        try { browser.close() }
                        finally { EventQueue.invokeLater { exitApplication() } }
                    }
                }
            },
            title = "VlxWebView Compose Acceptance",
            state = rememberWindowState(
                size = WINDOW_SIZE,
                position = ComposeScreen.centeredOn(WINDOW_SIZE),
            ),
        ) {
            if (showBrowser) {
                val remembered = this.rememberBrowserViewState(browser)
                state = remembered
                BrowserView(remembered, Modifier.fillMaxSize())
                SideEffect { windowReady.complete(window) }
            } else if (showScopedBrowser) {
                this.BrowserView(browser, Modifier.fillMaxSize())
            }
        }
    }
}

private fun runMultiButtonChecks() {
    browser.executeJavaScript("""
        window.__vlxButtonChanges = [];
        window.__vlxRecordButtonChange = event => {
            event.preventDefault();
            window.__vlxButtonChanges.push([event.type, event.button, event.buttons]);
        };
        document.addEventListener('mousedown', window.__vlxRecordButtonChange, true);
        document.addEventListener('mouseup', window.__vlxRecordButtonChange, true);
    """.trimIndent()).get(5, TimeUnit.SECONDS)
    try {
        dispatchMouse(MouseEvent.MOUSE_PRESSED, 30, 30, MouseEvent.BUTTON2, 1,
            InputEvent.BUTTON2_DOWN_MASK)
        dispatchMouse(MouseEvent.MOUSE_PRESSED, 30, 30, MouseEvent.BUTTON1, 1,
            InputEvent.BUTTON1_DOWN_MASK or InputEvent.BUTTON2_DOWN_MASK)
        dispatchMouse(MouseEvent.MOUSE_RELEASED, 30, 30, MouseEvent.BUTTON1, 1,
            InputEvent.BUTTON2_DOWN_MASK)
        dispatchMouse(MouseEvent.MOUSE_RELEASED, 30, 30, MouseEvent.BUTTON2, 1, 0)
        val delivered = awaitCondition {
            browser.executeJavaScript("String(window.__vlxButtonChanges.length)")
                .get(5, TimeUnit.SECONDS) == "4"
        }
        val pressed = browser.executeJavaScript("""
            window.__vlxButtonChanges.filter(e => e[0] === 'mousedown')
                .map(e => e[1] + ':' + e[2]).join(',')
        """.trimIndent()).get(5, TimeUnit.SECONDS)
        val released = browser.executeJavaScript("""
            window.__vlxButtonChanges.filter(e => e[0] === 'mouseup')
                .map(e => e[1] + ':' + e[2]).join(',')
        """.trimIndent()).get(5, TimeUnit.SECONDS)
        check("Pressing left button while holding middle button preserves button and chord mask: $pressed", delivered && pressed == "1:4,0:5")
        check("Releasing left then middle button preserves button and remaining mask: $released", delivered && released == "0:4,1:0")
    } finally {
        browser.executeJavaScript("""
            document.removeEventListener('mousedown', window.__vlxRecordButtonChange, true);
            document.removeEventListener('mouseup', window.__vlxRecordButtonChange, true);
            delete window.__vlxRecordButtonChange;
            delete window.__vlxButtonChanges;
        """.trimIndent()).get(5, TimeUnit.SECONDS)
    }
}

/** Drives synthetic public Compose TextInputService callbacks and verifies committed text in the live DOM without relying on the OS IME. */
private fun runImeSessionChecks() {
    val platform = SessionInputPlatform()
    val service = TextInputService(platform)
    val ime = ComposeIme(browser)
    browser.executeJavaScript("""
        (() => {
            const input = document.createElement('input');
            input.id = '__vlxSessionIme';
            input.style.cssText = 'position:fixed;left:30px;top:100px;z-index:9999';
            document.body.append(input);
            input.focus();
        })();
    """.trimIndent()).get(5, TimeUnit.SECONDS)
    browser.setFocus(true).get(5, TimeUnit.SECONDS)
    fun pageValue(): Any? = browser.executeJavaScript(
        "document.getElementById('__vlxSessionIme').value",
    ).get(5, TimeUnit.SECONDS)
    try {
        val first = onEventQueue {
            ime.start(service)
            platform.callbacks.single().also { it(listOf(CommitTextCommand("\u9996", 1))) }
        }
        check("Active Compose IME session commits text into the live page", awaitCondition { pageValue() == "\u9996" })

        onEventQueue {
            // stopInput also emits a callback to cover both synchronous dispose and delayed queue delivery.
            ime.stop()
            first(listOf(SetComposingTextCommand("\u8fdf", 1), CommitTextCommand("\u8fdf\u5230", 1)))
        }
        Thread.sleep(250)
        check("Stopping IME session rejects dispose-time and late queued commits",
            pageValue() == "\u9996" && onEventQueue { !ime.composing })

        val second = onEventQueue {
            ime.start(service)
            first(listOf(CommitTextCommand("\u65e7", 1)))
            platform.callbacks.last().also { it(listOf(CommitTextCommand("\u65b0", 1))) }
        }
        check("Restarted IME session accepts commits only from the current callback", awaitCondition { pageValue() == "\u9996\u65b0" })

        onEventQueue {
            ime.stop()
            first(listOf(CommitTextCommand("\u65e7\u7ec8", 1)))
            second(listOf(CommitTextCommand("\u65b0\u7ec8", 1)))
        }
        Thread.sleep(250)
        check("After final stop neither generation callback mutates the page and Browser stays alive",
            pageValue() == "\u9996\u65b0" && browser.isAlive && onEventQueue { !ime.composing })
    } finally {
        onEventQueue { ime.stop() }
        browser.executeJavaScript("""
            document.getElementById('__vlxSessionIme')?.remove();
            document.getElementById('text')?.focus();
        """.trimIndent()).get(5, TimeUnit.SECONDS)
    }
}

private class SessionInputPlatform : PlatformTextInputService {
    val callbacks = mutableListOf<(List<EditCommand>) -> Unit>()

    override fun startInput(value: TextFieldValue, imeOptions: ImeOptions,
        onEditCommand: (List<EditCommand>) -> Unit, onImeActionPerformed: (ImeAction) -> Unit) {
        callbacks.add(onEditCommand)
    }

    override fun stopInput() {
        callbacks.last()(listOf(CommitTextCommand("\u8fdf\u5378", 1)))
    }

    override fun showSoftwareKeyboard() = Unit
    override fun hideSoftwareKeyboard() = Unit
    override fun updateState(oldValue: TextFieldValue?, newValue: TextFieldValue) = Unit
}

private fun runCompositionChecks() {
    val previous = onEventQueue { state }
    onEventQueue { showBrowser = false }
    check("Removing BrowserView from composition closes state automatically", awaitCondition { previous.isClosed })

    onEventQueue { showBrowser = true }
    check("Remounting the same Browser creates a new active state", awaitCondition {
        onEventQueue { state !== previous && !state.isClosed }
    })
    browser.executeJavaScript("document.body.style.backgroundColor = '#edf1f5';")
        .get(5, TimeUnit.SECONDS)
    check("Remounted BrowserView continues displaying frames", awaitCondition { onEventQueue { state.framesDisplayed > 0 } })

    val replacement = onEventQueue { state }
    onEventQueue { showBrowser = false }
    if (!awaitCondition { replacement.isClosed }) {
        throw IllegalStateException("Previous state was not released before switching to WindowScope entry point")
    }
    onEventQueue { showScopedBrowser = true }
    browser.executeJavaScript("document.body.style.backgroundColor = '#f5f1ed'; window.scrollTo(0, 0);")
        .get(5, TimeUnit.SECONDS)
    Thread.sleep(1200)
    clickAt(UiTestPage.INPUT_X, UiTestPage.INPUT_Y)
    browser.executeJavaScript("(() => { const input = document.getElementById('text'); input.value = ''; input.focus(); })();")
        .get(5, TimeUnit.SECONDS)
    type("WindowScope")
    Thread.sleep(500)
    val value = browser.executeJavaScript("window.__typed").get(5, TimeUnit.SECONDS)
    check("WindowScope BrowserView forwards synthetic keyboard input", value == "WindowScope")

    onEventQueue { showScopedBrowser = false }
    check("Leaving WindowScope BrowserView releases Browser attachment", awaitCondition {
        onEventQueue {
            try {
                BrowserViewState(browser).use { true }
            } catch (stillAttached: IllegalStateException) {
                false
            }
        }
    })
}

private fun awaitCondition(condition: () -> Boolean): Boolean {
    val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
    do {
        if (condition()) return true
        Thread.sleep(20)
    } while (System.nanoTime() < until)
    return condition()
}

private fun runChecks() {
    Thread.sleep(2500) // Wait for the initial frame; Compose Desktop initializes slightly slower than the other UI toolkits.

    // ---------------------------------------------------------------- 1. Rendering
    println("1. Load live page and verify non-blank rendering and swatch color")
    val first = FrameChecks.read(browser.frameBuffer())
    val width = browser.frameBuffer().width()
    val height = browser.frameBuffer().height()
    FrameChecks.savePng(first, width, height, OUTPUT_DIR.resolve("1-first-frame.png"))
    check("Rendered frame is not a blank solid color", !FrameChecks.isBlank(first, width, height))
    check("Component has displayed frames (framesDisplayed = ${state.framesDisplayed})", state.framesDisplayed > 0)

    val scale = browser.frameBuffer().scaleFactor()
    // Sample the center of the top-left color swatch, scaling logical CSS coordinates to physical frame pixels.
    val swatch = (UiTestPage.SWATCH_SIZE / 2 * scale).toInt()
    val actual = FrameChecks.rgbAt(first, width, swatch, swatch)
    check(
        "Top-left color swatch matches expected RGB: actual #%06X, expected #%06X"
            .format(actual, UiTestPage.SWATCH_COLOR),
        FrameChecks.colorClose(actual, UiTestPage.SWATCH_COLOR, 8),
    )

    // ---------------------------------------------------------------- 2. Mouse
    println()
    println("2. Click link to navigate and scroll page with mouse wheel")
    clickAt(UiTestPage.LINK_X, UiTestPage.LINK_Y)
    Thread.sleep(2500)
    val title = browser.title()
    check("Link click navigated to new page with title \"$title\"", title == "Second Page")
    val afterClick = FrameChecks.read(browser.frameBuffer())
    FrameChecks.savePng(
        afterClick, browser.frameBuffer().width(), browser.frameBuffer().height(),
        OUTPUT_DIR.resolve("2-after-link-click.png"),
    )
    check("Frame buffer pixels changed after link click", !FrameChecks.same(first, afterClick))

    browser.goBack().get(5, TimeUnit.SECONDS)
    Thread.sleep(2000)

    // Positive wheel rotation in AWT scrolls downward, matching Compose Desktop's convention.
    scrollNotches(15)
    Thread.sleep(1200)
    val scrolled = toLong(browser.executeJavaScript("window.__scrolled").get(5, TimeUnit.SECONDS))
    check("Mouse wheel scrolled page downward (window.scrollY = $scrolled)", scrolled > 100)
    FrameChecks.savePng(
        FrameChecks.read(browser.frameBuffer()), browser.frameBuffer().width(), browser.frameBuffer().height(),
        OUTPUT_DIR.resolve("2-after-scroll.png"),
    )

    // ---------------------------------------------------------------- 3. Keyboard
    println()
    println("3. Type characters into input field and verify DOM value")
    browser.executeJavaScript("window.scrollTo(0, 0)").get(5, TimeUnit.SECONDS)
    Thread.sleep(600)
    clickAt(UiTestPage.INPUT_X, UiTestPage.INPUT_Y)
    Thread.sleep(600)
    val typed = "Hello-2026"
    type(typed)
    Thread.sleep(1000)
    val value = browser.executeJavaScript("window.__typed").get(5, TimeUnit.SECONDS)
    check("Input field received \"$value\" matching typed \"$typed\"", value == typed)
    FrameChecks.savePng(
        FrameChecks.read(browser.frameBuffer()), browser.frameBuffer().width(), browser.frameBuffer().height(),
        OUTPUT_DIR.resolve("3-after-typing.png"),
    )

    // ---------------------------------------------------------------- 4. Resize & HiDPI
    println()
    println("4. Verify window resize negotiation and HiDPI sharpness")
    val screenScale = ComposeScreen.scale()
    check(
        "Host renders at the display's native scale factor: screen %.2fx, frame %.2fx"
            .format(screenScale, browser.frameBuffer().scaleFactor()),
        abs(browser.frameBuffer().scaleFactor() - screenScale) < 0.01,
    )
    check(
        "Physical frame width equals logical width * scale factor: %d = %d x %.2f"
            .format(browser.frameBuffer().width(), browser.frameBuffer().logicalWidth(), screenScale),
        browser.frameBuffer().width() == Math.round(browser.frameBuffer().logicalWidth() * screenScale).toInt(),
    )

    if (screenScale > 1.5) {
        checkSharpness(screenScale)
    } else {
        println("  (Current display is not HiDPI/Retina; skipping sharpness comparison)")
    }

    val window = windowReady.get()
    onEventQueue { window.setSize(window.width - 220, window.height - 140) }
    Thread.sleep(2500)
    check(
        "Logical frame size settled after window resize: %dx%d"
            .format(browser.frameBuffer().logicalWidth(), browser.frameBuffer().logicalHeight()),
        state.sizeSettled(),
    )
    val resized = FrameChecks.read(browser.frameBuffer())
    FrameChecks.savePng(
        resized, browser.frameBuffer().width(), browser.frameBuffer().height(),
        OUTPUT_DIR.resolve("4-after-resize.png"),
    )
    check(
        "Resized frame is non-blank",
        !FrameChecks.isBlank(resized, browser.frameBuffer().width(), browser.frameBuffer().height()),
    )
    println(
        "  Resize negotiations: %d, failures: %d, total frames displayed: %d"
            .format(state.resizeNegotiations, state.negotiationFailures, state.framesDisplayed),
    )
    check("Zero resize negotiation failures", state.negotiationFailures == 0L)
}

/**
 * Measures HiDPI rendering sharpness by comparing the horizontal adjacent-pixel luminance
 * gradient (edge energy) of a frame rendered at the native scale factor against a 1x frame
 * upscaled to the same physical dimensions. Native HiDPI text edges have significantly higher edge energy.
 */
private fun checkSharpness(screenScale: Double) {
    val logicalWidth = browser.frameBuffer().logicalWidth()
    val logicalHeight = browser.frameBuffer().logicalHeight()
    val physicalWidth = browser.frameBuffer().width()
    val physicalHeight = browser.frameBuffer().height()
    val retina = FrameChecks.read(browser.frameBuffer())
    FrameChecks.savePng(
        retina, physicalWidth, physicalHeight, OUTPUT_DIR.resolve("4-native-scale-render.png"),
    )

    browser.resize(logicalWidth, logicalHeight, 1.0).get(10, TimeUnit.SECONDS)
    Thread.sleep(2000)
    val plain = FrameChecks.read(browser.frameBuffer())
    val stretched = FrameChecks.scaleTo(
        plain, browser.frameBuffer().width(), browser.frameBuffer().height(), physicalWidth, physicalHeight,
    )
    FrameChecks.savePng(
        stretched, physicalWidth, physicalHeight, OUTPUT_DIR.resolve("4-1x-upscaled-render.png"),
    )

    val sharp = FrameChecks.edgeEnergy(retina, physicalWidth, physicalHeight)
    val blurry = FrameChecks.edgeEnergy(stretched, physicalWidth, physicalHeight)
    println(
        "  At %dx%d physical pixels: native render edge energy %.1f vs. upscaled 1x %.1f"
            .format(physicalWidth, physicalHeight, sharp, blurry),
    )
    check("Native HiDPI render has significantly higher detail than upscaled 1x render", sharp > blurry * 1.15)

    browser.resize(logicalWidth, logicalHeight, screenScale).get(10, TimeUnit.SECONDS)
    Thread.sleep(1500)
}

// ---------------------------------------------------------------- Synthetic input

/**
 * Finds the deepest AWT component receiving input at the given content-pane coordinates.
 *
 * Compose Desktop renders into an internal AWT canvas nested inside container layers;
 * resolving the deepest component at (x, y) reliably targets the active input surface.
 */
private fun targetAt(x: Int, y: Int): Component {
    val window = windowReady.get()
    return SwingUtilities.getDeepestComponentAt(window.contentPane, x, y) ?: window.contentPane
}

/** Dispatches a synthetic mouse move, press, and release at logical page coordinates (x, y). */
private fun clickAt(x: Int, y: Int) {
    dispatchMouse(MouseEvent.MOUSE_MOVED, x, y, MouseEvent.NOBUTTON, 0, 0)
    dispatchMouse(
        MouseEvent.MOUSE_PRESSED, x, y, MouseEvent.BUTTON1, 1, InputEvent.BUTTON1_DOWN_MASK,
    )
    dispatchMouse(MouseEvent.MOUSE_RELEASED, x, y, MouseEvent.BUTTON1, 1, 0)
}

private fun dispatchMouse(id: Int, x: Int, y: Int, button: Int, clickCount: Int, modifiers: Int) {
    val target = targetAt(x, y)
    val point = SwingUtilities.convertPoint(windowReady.get().contentPane, x, y, target)
    onEventQueue {
        target.dispatchEvent(
            MouseEvent(
                target, id, System.currentTimeMillis(), modifiers,
                point.x, point.y, clickCount, false, button,
            ),
        )
    }
}

/** Scrolls at the center of the window. Positive wheel rotation scrolls downward in AWT. */
private fun scrollNotches(notches: Int) {
    val window = windowReady.get()
    val x = window.contentPane.width / 2
    val y = window.contentPane.height / 2
    val target = targetAt(x, y)
    val point = SwingUtilities.convertPoint(window.contentPane, x, y, target)
    onEventQueue {
        target.dispatchEvent(
            MouseWheelEvent(
                target, MouseEvent.MOUSE_WHEEL, System.currentTimeMillis(), 0,
                point.x, point.y, 0, false,
                MouseWheelEvent.WHEEL_UNIT_SCROLL, 1, notches,
            ),
        )
    }
}

/** Types text character by character, dispatching KEY_PRESSED, KEY_TYPED, and KEY_RELEASED events. */
private fun type(text: String) {
    for (c in text) {
        val keyCode = awtKeyCodeFor(c)
        val modifiers = if (c.isUpperCase()) InputEvent.SHIFT_DOWN_MASK else 0
        val target = focusTarget()
        onEventQueue {
            val now = System.currentTimeMillis()
            target.dispatchEvent(
                KeyEvent(target, KeyEvent.KEY_PRESSED, now, modifiers, keyCode, c),
            )
            target.dispatchEvent(
                KeyEvent(target, KeyEvent.KEY_TYPED, now, modifiers, KeyEvent.VK_UNDEFINED, c),
            )
            target.dispatchEvent(
                KeyEvent(target, KeyEvent.KEY_RELEASED, now, modifiers, keyCode, c),
            )
        }
        Thread.sleep(40)
    }
}

/** Returns the current focus owner in the window, falling back to the component at the window center. */
private fun focusTarget(): Component {
    val window = windowReady.get()
    return window.mostRecentFocusOwner
        ?: targetAt(window.contentPane.width / 2, window.contentPane.height / 2)
}

/** Maps characters used in acceptance tests (letters, digits, hyphen, period, space) to AWT virtual key codes. */
private fun awtKeyCodeFor(c: Char): Int = when {
    c.isLetter() -> KeyEvent.VK_A + (c.uppercaseChar() - 'A')
    c.isDigit() -> KeyEvent.VK_0 + (c - '0')
    c == '-' -> KeyEvent.VK_MINUS
    c == '.' -> KeyEvent.VK_PERIOD
    c == ' ' -> KeyEvent.VK_SPACE
    else -> KeyEvent.VK_UNDEFINED
}

// ---------------------------------------------------------------- Utilities

/** Runs [action] synchronously on the AWT Event Dispatch Thread and returns its result. */
private fun <T> onEventQueue(action: () -> T): T {
    if (EventQueue.isDispatchThread()) return action()
    var result: Result<T>? = null
    EventQueue.invokeAndWait { result = runCatching(action) }
    return result!!.getOrThrow()
}

private fun toLong(value: Any?): Long = (value as? Number)?.toLong() ?: -1

private fun check(description: String, passed: Boolean) {
    checks++
    println((if (passed) "  PASS  " else "  FAIL  ") + description)
    if (!passed) {
        failures.add(description)
    }
}
