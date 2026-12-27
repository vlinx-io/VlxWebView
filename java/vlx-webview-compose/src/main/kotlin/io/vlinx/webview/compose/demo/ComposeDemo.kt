package io.vlinx.webview.compose.demo

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.Button
import androidx.compose.material.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import java.awt.EventQueue
import java.util.function.Consumer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import io.vlinx.webview.compose.BrowserViewState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import io.vlinx.webview.Browser
import io.vlinx.webview.BrowserEvent
import io.vlinx.webview.BrowserOptions
import io.vlinx.webview.compose.BrowserView
import kotlin.system.exitProcess

/**
 * Launches an interactive browser window using the Compose Desktop component, complete with
 * an address bar, back/forward/reload controls, and a browser viewport.
 *
 * ```
 * java -cp <core>:<compose-module>:<compose-jars> \
 *      -Dvlxwebview.host=<path-to-vlxhost> \
 *      io.vlinx.webview.compose.demo.ComposeDemoKt [url]
 * ```
 *
 * Note the `Kt` suffix on the main class name, which Kotlin generates for top-level `main` functions.
 * Opens the window on a secondary display when available.
 */
private val WINDOW_SIZE = DpSize(1100.dp, 760.dp)

fun main(args: Array<String>) {
    val host = BrowserOptions.defaultHostExecutable()
    if (host == null) {
        System.err.println("Host executable not found; specify via -Dvlxwebview.host=<path>")
        exitProcess(2)
    }
    val startUrl = args.firstOrNull() ?: "https://example.com"

    val browser = Browser.launch(
        BrowserOptions.builder()
            .hostExecutable(host)
            .url(startUrl)
            .size(WINDOW_SIZE.width.value.toInt(), WINDOW_SIZE.height.value.toInt() - 40)
            .deviceScaleFactor(ComposeScreen.scale())
            .build(),
    )
    val closing = AtomicBoolean()

    application {
        var address by remember { mutableStateOf(startUrl) }
        var title by remember { mutableStateOf("VlxWebView Compose") }

        val viewState = remember(browser) { BrowserViewState(browser) }
        DisposableEffect(browser) {
            val listener = Consumer<BrowserEvent> { event ->
                EventQueue.invokeLater {
                    if (browser.isAlive) {
                        when (event) {
                            is BrowserEvent.LoadStarted -> address = event.url()
                            is BrowserEvent.TitleChanged -> title = event.title() + " - VlxWebView Compose"
                            else -> Unit
                        }
                    }
                }
            }
            browser.addListener(listener)
            onDispose {
                browser.removeListener(listener)
                viewState.close()
            }
        }

        Window(
            onCloseRequest = {
                if (closing.compareAndSet(false, true)) {
                    viewState.close()
                    thread(name = "compose-browser-close") {
                        try { browser.close() }
                        finally { EventQueue.invokeLater { exitApplication() } }
                    }
                }
            },
            title = title,
            state = rememberWindowState(
                size = WINDOW_SIZE,
                position = ComposeScreen.centeredOn(WINDOW_SIZE),
            ),
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(4.dp)) {
                    Button(onClick = { browser.goBack() }) { Text("←") }
                    Button(onClick = { browser.goForward() }) { Text("→") }
                    Button(onClick = { browser.reload() }) { Text("⟳") }
                    BasicTextField(
                        value = address,
                        onValueChange = { address = it },
                        modifier = Modifier.weight(1f).padding(8.dp),
                    )
                }
                BrowserView(browser, Modifier.weight(1f).fillMaxWidth(), viewState, ownerWindow = window)
            }
        }
    }
}
