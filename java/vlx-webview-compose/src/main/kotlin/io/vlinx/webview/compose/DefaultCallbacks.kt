package io.vlinx.webview.compose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.Button
import androidx.compose.material.Text
import androidx.compose.material.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.rememberDialogState
import io.vlinx.webview.Browser
import io.vlinx.webview.FileDialogRequest
import io.vlinx.webview.callback.HandlerRegistration
import io.vlinx.webview.dialog.JsDialogs
import io.vlinx.webview.download.Downloads
import io.vlinx.webview.dialog.JsDialogRequest
import io.vlinx.webview.dialog.JsDialogResponse
import io.vlinx.webview.dialog.JsDialogType
import io.vlinx.webview.download.Download
import io.vlinx.webview.download.DownloadDecision
import java.awt.Dialog
import java.awt.EventQueue
import java.awt.FileDialog
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.awt.Window
import java.io.File
import java.util.Locale
import javax.swing.JFileChooser
import javax.swing.JDialog
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

/** Compose holds presentation state only; core services enforce handler selection, timeouts, and single-shot replies. */
internal class DefaultCallbacks(
    private val jsDialogs: JsDialogs,
    private val downloadService: Downloads,
    private val enqueueUi: (() -> Unit) -> Unit,
) : AutoCloseable {
    constructor(browser: Browser, enqueueUi: (() -> Unit) -> Unit) :
        this(browser.jsDialogs(), browser.downloads(), enqueueUi) {
        this.browser = browser
    }
    private var browser: Browser? = null
    internal data class PendingDialog(val request: JsDialogRequest, val result: CompletableFuture<JsDialogResponse>)
    internal val dialogs = mutableStateListOf<PendingDialog>()
    private val requests = ConcurrentHashMap.newKeySet<CompletableFuture<*>>()
    private val windows = ConcurrentHashMap<CompletableFuture<*>, Window>()
    private var js: HandlerRegistration? = null
    private var downloads: HandlerRegistration? = null
    private var files: HandlerRegistration? = null
    private var menu: DefaultContextMenuPresenter? = null
    private var attachment: Any? = null
    @Volatile private var attached = false
    @Volatile private var owner: Window? = null
    @Volatile var ready: CompletableFuture<Void> = CompletableFuture.completedFuture(null)
        private set

    @Synchronized
    fun attach(owner: Window?) {
        this.owner = owner
        if (js != null) return
        attached = true
        val currentAttachment = Any().also { attachment = it }
        js = jsDialogs.registerDefaultHandler(this) { dialog(it, currentAttachment) }
        downloads = downloadService.registerDefaultHandler(this) { download(it, currentAttachment) }
        files = browser?.registerDefaultFileDialogHandler(this) { fileDialog(it, currentAttachment) }
        menu?.attach()
        updateReady()
    }

    @Synchronized
    fun configureContextMenu(anchor: () -> java.awt.Component?,
                             toComponent: (io.vlinx.webview.ui.Point) -> java.awt.Point?) {
        val current = browser ?: return
        menu?.close()
        menu = DefaultContextMenuPresenter(current.contextMenu(), anchor, toComponent)
        if (attached) menu?.attach()
        updateReady()
    }

    private fun updateReady() {
        ready = CompletableFuture.allOf(js?.ready() ?: CompletableFuture.completedFuture(null),
            downloads?.ready() ?: CompletableFuture.completedFuture(null),
            files?.ready() ?: CompletableFuture.completedFuture(null),
            menu?.ready() ?: CompletableFuture.completedFuture(null))
    }

    @Synchronized
    private fun <T> request(expectedAttachment: Any): CompletableFuture<T> {
        val result = CompletableFuture<T>()
        if (!attached || attachment !== expectedAttachment) {
            result.cancel(false)
            return result
        }
        requests.add(result)
        result.whenComplete { _, _ -> requests.remove(result) }
        return result
    }

    private fun dialog(request: JsDialogRequest, expectedAttachment: Any): CompletableFuture<JsDialogResponse> {
        val result = request<JsDialogResponse>(expectedAttachment)
        if (result.isDone) return result
        result.whenComplete { _, _ -> enqueueUi { dialogs.removeAll { it.result === result } } }
        enqueueUi { if (!result.isDone) dialogs.add(PendingDialog(request, result)) }
        return result
    }

    private fun download(download: Download, expectedAttachment: Any): CompletableFuture<DownloadDecision> {
        val result = request<DownloadDecision>(expectedAttachment)
        if (result.isDone) return result
        result.whenComplete { _, _ ->
            EventQueue.invokeLater { windows.remove(result)?.dispose() }
        }
        EventQueue.invokeLater {
            if (result.isDone) return@invokeLater
            try {
                val parent = owner
                val chooser = if (parent is Dialog) FileDialog(parent, "Save File", FileDialog.SAVE)
                    else FileDialog(parent as? Frame, "Save File", FileDialog.SAVE)
                chooser.file = download.target().suggestedFileName()
                windows[result] = chooser
                val bounds = secondaryBounds()
                chooser.setLocation(bounds.x + maxOf(0, (bounds.width - chooser.width) / 2),
                    bounds.y + maxOf(0, (bounds.height - chooser.height) / 2))
                if (result.isDone) { chooser.dispose(); return@invokeLater }
                chooser.isVisible = true
                val file = chooser.file
                result.complete(if (file == null) DownloadDecision.cancel()
                    else DownloadDecision.saveTo(Path.of(chooser.directory, file)))
            } catch (error: RuntimeException) {
                result.completeExceptionally(error)
            }
        }
        return result
    }

    private fun fileDialog(request: FileDialogRequest, expectedAttachment: Any): CompletableFuture<List<Path>> {
        val result = request<List<Path>>(expectedAttachment)
        if (result.isDone) return result
        result.whenComplete { _, _ ->
            EventQueue.invokeLater { windows.remove(result)?.dispose() }
        }
        EventQueue.invokeLater {
            if (result.isDone) return@invokeLater
            if (!attached) { result.cancel(false); return@invokeLater }
            try {
                val mac = System.getProperty("os.name", "").lowercase(Locale.ROOT).contains("mac")
                val chosen = if (request.mode() == FileDialogRequest.Mode.OPEN_FOLDER && !mac)
                    chooseFolder(request, result) else chooseNative(request, result)
                result.complete(chosen.toList())
            } catch (error: RuntimeException) {
                result.completeExceptionally(error)
            }
        }
        return result
    }

    private fun chooseNative(request: FileDialogRequest, result: CompletableFuture<List<Path>>): List<Path> {
        val save = request.mode() == FileDialogRequest.Mode.SAVE
        val folder = request.mode() == FileDialogRequest.Mode.OPEN_FOLDER
        val title = request.title().ifBlank { if (save) "Save" else "Open" }
        val parent = owner
        val mode = if (save) FileDialog.SAVE else FileDialog.LOAD
        val chooser = if (parent is Dialog) FileDialog(parent, title, mode)
            else FileDialog(parent as? Frame, title, mode)
        chooser.isMultipleMode = request.mode().allowsMultiple()
        windows[result] = chooser
        if (request.defaultPath().isNotBlank()) {
            val initial = File(request.defaultPath())
            if (initial.isDirectory) chooser.directory = initial.path
            else {
                initial.parent?.let { chooser.directory = it }
                chooser.file = initial.name
            }
        }
        val extensions = request.filters().flatMap { it.extensionList() }
        if (extensions.isNotEmpty() && !save) {
            chooser.setFilenameFilter { directory, name ->
                File(directory, name).isDirectory || extensions.any {
                    name.lowercase(Locale.ROOT).endsWith("." + it.lowercase(Locale.ROOT))
                }
            }
            val windowsOs = System.getProperty("os.name", "").lowercase(Locale.ROOT).contains("win")
            if (windowsOs && chooser.file == null) chooser.file = extensions.joinToString(";") { "*.$it" }
        }
        position(chooser)
        val folderProperty = "apple.awt.fileDialogForDirectories"
        val previous = System.getProperty(folderProperty)
        if (folder) System.setProperty(folderProperty, "true")
        try {
            if (result.isDone) return emptyList()
            chooser.isVisible = true
            return chooser.files.map { it.toPath() }
        } finally {
            chooser.dispose()
            if (folder) {
                if (previous == null) System.clearProperty(folderProperty)
                else System.setProperty(folderProperty, previous)
            }
        }
    }

    private fun chooseFolder(request: FileDialogRequest, result: CompletableFuture<List<Path>>): List<Path> {
        val chooser = JFileChooser()
        chooser.dialogTitle = request.title().ifBlank { "Open Folder" }
        chooser.fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
        if (request.defaultPath().isNotBlank()) chooser.currentDirectory = File(request.defaultPath())
        val window = JDialog(owner, chooser.dialogTitle, Dialog.ModalityType.APPLICATION_MODAL)
        window.defaultCloseOperation = JDialog.DISPOSE_ON_CLOSE
        window.contentPane = chooser
        val chosen = mutableListOf<Path>()
        chooser.addActionListener {
            if (it.actionCommand == JFileChooser.APPROVE_SELECTION)
                chooser.selectedFile?.let { file -> chosen.add(file.toPath()) }
            window.dispose()
        }
        window.pack()
        position(window)
        windows[result] = window
        try {
            if (!result.isDone) window.isVisible = true
            return chosen.toList()
        } finally {
            window.dispose()
        }
    }

    private fun position(window: Window) {
        val bounds = secondaryBounds()
        window.setLocation(bounds.x + maxOf(0, (bounds.width - window.width) / 2),
            bounds.y + maxOf(0, (bounds.height - window.height) / 2))
    }

    @Synchronized
    override fun close() {
        attached = false
        attachment = null
        menu?.close()
        files?.close()
        files = null
        js?.close()
        downloads?.close()
        js = null
        downloads = null
        requests.toList().forEach { it.cancel(false) }
        dialogs.clear()
        owner = null
    }
}

private fun secondaryBounds(): java.awt.Rectangle {
    val environment = GraphicsEnvironment.getLocalGraphicsEnvironment()
    val primary = environment.defaultScreenDevice
    return (environment.screenDevices.firstOrNull { it != primary } ?: primary).defaultConfiguration.bounds
}

@Composable
internal fun DefaultDialogs(callbacks: DefaultCallbacks) {
    val pending = callbacks.dialogs.firstOrNull() ?: return
    val request = pending.request
    var text by remember(pending) { mutableStateOf(request.defaultText()) }
    val bounds = remember(pending) { secondaryBounds() }
    DialogWindow(
        onCloseRequest = { pending.result.complete(JsDialogResponse.cancel()) },
        title = if (request.type() == JsDialogType.BEFORE_UNLOAD) "Leave this page?" else "Page Message",
        state = rememberDialogState(
            position = WindowPosition((bounds.x + maxOf(0, (bounds.width - 440) / 2)).dp,
                (bounds.y + maxOf(0, (bounds.height - 240) / 2)).dp),
            size = DpSize(440.dp, 240.dp),
        ),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(request.message())
            if (request.type() == JsDialogType.PROMPT) {
                TextField(value = text, onValueChange = { text = it }, singleLine = true,
                    modifier = Modifier.fillMaxWidth())
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = {
                    pending.result.complete(if (request.type() == JsDialogType.PROMPT)
                        JsDialogResponse.ok(text) else JsDialogResponse.ok())
                }) {
                    Text(if (request.type() == JsDialogType.BEFORE_UNLOAD) "Leave" else "OK")
                }
                if (request.type() != JsDialogType.ALERT) {
                    Button(onClick = { pending.result.complete(JsDialogResponse.cancel()) }) {
                        Text(if (request.type() == JsDialogType.BEFORE_UNLOAD) "Stay" else "Cancel")
                    }
                }
            }
        }
    }
}
