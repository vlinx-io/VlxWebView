package samples

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.AlertDialog
import androidx.compose.material.Button
import androidx.compose.material.OutlinedTextField
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import io.vlinx.webview.Engine
import io.vlinx.webview.EngineOptions
import io.vlinx.webview.RenderingMode
import io.vlinx.webview.browser.event.TitleChanged
import io.vlinx.webview.compose.BrowserView
import java.awt.EventQueue
import java.awt.GraphicsEnvironment
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Compose Desktop sample: a browser window with an address bar. Follows the same lifecycle as the
 * Swing sample: create an engine, create a browser, embed it in a view, and close the engine on exit.
 *
 * The Compose integration uses AWT FileDialog by default for file pickers, which provides native OS
 * panels on macOS and Windows.
 */
private val WINDOW_SIZE = DpSize(1200.dp, 800.dp)

fun main(args: Array<String>) {
    val startUrl = args.firstOrNull() ?: "https://www.example.com/"
    val dataDir = Path.of(System.getProperty("user.home"), ".compose-browser-sample")

    // Engine: extracts the platform browser host from the dependency JAR into the temp directory on first run, then reuses it
    val engine = Engine.newInstance(
        EngineOptions.newBuilder(RenderingMode.OFF_SCREEN)
            .userDataDir(dataDir.resolve("profile"))
            .build(),
    )
    val browser = engine.newBrowser()
    val closing = AtomicBoolean()

    application {
        var address by remember { mutableStateOf(startUrl) }
        var title by remember { mutableStateOf("vlx-webview Compose Sample") }
        var shownTitle by remember { mutableStateOf<String?>(null) }

        remember {
            // Browser event callbacks run off the UI thread; hop back to the AWT event thread before mutating Compose state
            browser.on(TitleChanged::class.java) { event ->
                EventQueue.invokeLater { title = event.title() + " - vlx-webview Compose Sample" }
            }
        }

        Window(
            onCloseRequest = {
                // Closing the engine blocks briefly while shutting down browsers and the host process; run on a background thread
                if (closing.compareAndSet(false, true)) {
                    thread(name = "close-engine") {
                        try { engine.close() } finally { EventQueue.invokeLater { exitApplication() } }
                    }
                }
            },
            title = title,
            state = rememberWindowState(size = WINDOW_SIZE, position = secondaryScreenPosition()),
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().padding(6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = address,
                        onValueChange = { address = it },
                        singleLine = true,
                        modifier = Modifier.weight(1f).onPreviewKeyEvent {
                            if (it.key == Key.Enter) { browser.navigation().loadUrl(address.trim()); true } else false
                        },
                    )
                    Button(onClick = { browser.navigation().loadUrl(address.trim()) }) { Text("Open") }
                    // Execute JavaScript in the page from Java/Kotlin and receive the result asynchronously
                    Button(onClick = {
                        browser.mainFrame().ifPresent { frame ->
                            frame.executeJavaScript<String>("document.title") { pageTitle ->
                                EventQueue.invokeLater { shownTitle = pageTitle }
                            }
                        }
                    }) { Text("Read Title") }
                    Button(onClick = { browser.navigation().loadUrl(testPage(dataDir).toUri().toString()) }) {
                        Text("Dialog Test")
                    }
                }
                // View: renders the browser inside the window and disposes automatically when leaving composition
                BrowserView(browser, Modifier.weight(1f).fillMaxWidth())
            }

            shownTitle?.let { pageTitle ->
                AlertDialog(
                    onDismissRequest = { shownTitle = null },
                    title = { Text("Read Title") },
                    text = { Text("Page title: $pageTitle") },
                    confirmButton = { TextButton(onClick = { shownTitle = null }) { Text("OK") } },
                )
            }
        }

        // Load the initial URL only on first composition; calling loadUrl directly in application{} would reload on every recomposition
        LaunchedEffect(Unit) { browser.navigation().loadUrl(startUrl) }
    }
}

private fun testPage(dataDir: Path): Path {
    val page = Files.createDirectories(dataDir).resolve("dialogs.html")
    object {}.javaClass.getResourceAsStream("/samples/dialogs.html")!!.use { input ->
        Files.copy(input, page, StandardCopyOption.REPLACE_EXISTING)
    }
    return page
}

/** Centers the window on a secondary display if available, or on the primary display otherwise. */
private fun secondaryScreenPosition(): WindowPosition {
    val env = GraphicsEnvironment.getLocalGraphicsEnvironment()
    val main = env.defaultScreenDevice
    val target = env.screenDevices.firstOrNull { it != main } ?: main
    val bounds = target.defaultConfiguration.bounds
    return WindowPosition(
        (bounds.x + (bounds.width - WINDOW_SIZE.width.value.toInt()) / 2).dp,
        (bounds.y + (bounds.height - WINDOW_SIZE.height.value.toInt()) / 2).dp,
    )
}
