package io.vlinx.webview.compose

import io.vlinx.webview.compose.graphics.toBufferedImage
import io.vlinx.webview.dialog.JsDialogs
import io.vlinx.webview.dialog.JsDialogResponse
import io.vlinx.webview.download.Downloads
import io.vlinx.webview.protocol.*
import java.awt.EventQueue
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/** Headless Compose default callback state integration checks without CEF or native windows. */
private class CallbackHost : HostChannel {
    val sent = CopyOnWriteArrayList<Message>()
    override fun send(type: Int, body: ByteArray): CompletableFuture<Message> {
        sent.add(Message(type, 1, body))
        return CompletableFuture.completedFuture(Message(MessageType.OK, 1, byteArrayOf()))
    }
    fun replies(): List<Message> = sent.filter { it.type() == MessageType.JS_DIALOG_RESULT }
}

private fun confirmation(id: Long) = Message.event(MessageType.JS_DIALOG, BodyWriter().i64(id).i32(1)
    .string("https://example.invalid").string("Internal callback check").string("").u8(0).toBytes())

/** Captures the registered core handler to simulate an owner revocation race after handler selection. */
@Suppress("UNCHECKED_CAST")
private fun registeredDialog(js: JsDialogs): java.util.function.Function<
        io.vlinx.webview.dialog.JsDialogRequest, java.util.concurrent.CompletionStage<JsDialogResponse>> {
    val handlers = JsDialogs::class.java.getDeclaredField("handlers").apply { isAccessible = true }.get(js)
    val entries = handlers.javaClass.getDeclaredField("defaults").apply { isAccessible = true }.get(handlers) as List<*>
    val entry = entries.first()!!
    return entry.javaClass.getDeclaredField("handler").apply { isAccessible = true }.get(entry)
        as java.util.function.Function<io.vlinx.webview.dialog.JsDialogRequest,
            java.util.concurrent.CompletionStage<JsDialogResponse>>
}

fun main() {
    var checks = 0
    fun check(name: String, passed: Boolean) {
        if (!passed) throw AssertionError(name)
        checks++
        println("PASS $name")
    }
    val host = CallbackHost()
    val js = JsDialogs(host)
    val downloads = Downloads(host)
    val actions = ConcurrentLinkedQueue<() -> Unit>()
    val callbacks = DefaultCallbacks(js, downloads) { actions.add(it) }
    fun ui(action: () -> Unit = {}) {
        EventQueue.invokeAndWait {
            while (true) (actions.poll() ?: break).invoke()
            action()
        }
    }
    fun await(condition: () -> Boolean) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condition() && System.nanoTime() < until) Thread.sleep(10)
        if (!condition()) throw AssertionError("Timed out waiting for condition")
    }
    try {
        ui { callbacks.attach(null) }
        callbacks.ready.get(5, TimeUnit.SECONDS)
        val oldHandler = registeredDialog(js)
        fun checkRevoked(label: String) {
            val queued = actions.size
            val result = oldHandler.apply(io.vlinx.webview.dialog.JsDialogRequest(99,
                io.vlinx.webview.dialog.JsDialogType.CONFIRM, "https://example.invalid",
                "Stale registration late arrival", "", false)).toCompletableFuture()
            try { check(label, result.isCancelled && actions.size == queued) }
            finally { result.cancel(false) }
        }
        val bitmap = io.vlinx.webview.ui.Bitmap.of(1, 1, byteArrayOf(0, 0, 64, 128.toByte()))
        val pixel = bitmap.toBufferedImage().getRGB(0, 0)
        check("BGRA premultiplied pixel preserves red channel and alpha", pixel ushr 24 == 128 &&
            kotlin.math.abs((pixel ushr 16 and 255) - 128) <= 1 && pixel and 0xFFFF == 0)
        var emptyRejected = false
        try { io.vlinx.webview.ui.Bitmap.empty().toBufferedImage() }
        catch (expected: IllegalStateException) { emptyRejected = true }
        check("Empty bitmap explicitly rejects conversion", emptyRejected)
        check("Both default services confirm registration", host.sent.count { it.type() == MessageType.JS_DIALOG_CONFIG
            || it.type() == MessageType.DOWNLOAD_CONFIG } == 2)
        CompletableFuture.runAsync { js.onEvent(confirmation(1)) }.get(2, TimeUnit.SECONDS)
        check("Event dispatch returns while awaiting user response", host.replies().isEmpty())
        ui {
            check("Pending dialog state is exposed only on the UI queue", EventQueue.isDispatchThread() && callbacks.dialogs.size == 1)
            callbacks.dialogs.single().result.complete(JsDialogResponse.ok())
        }
        ui { check("Completion removes pending dialog state", callbacks.dialogs.isEmpty()) }
        val first = host.replies().single().reader()
        check("User response is encoded for the matching request", first.i64() == 1L && first.i32() == 0)
        js.setHandlerTimeout(Duration.ofMillis(20))
        js.onEvent(confirmation(2))
        await { host.replies().size == 2 }
        ui { check("Timeout revokes unshown dialog state", callbacks.dialogs.isEmpty()) }
        ui {
            js.onEvent(confirmation(3)); callbacks.close()
            checkRevoked("Old handler cancels immediately after close without queuing UI work")
        }
        ui { check("Closing registration revokes pending dialog state", callbacks.dialogs.isEmpty()) }
        Thread.sleep(50)
        check("Late UI task does not append extra reply", host.replies().size == 3)
        js.setHandlerTimeout(Duration.ofSeconds(5))
        ui {
            callbacks.attach(null)
            checkRevoked("Old registration stays revoked after re-attach")
        }
        callbacks.ready.get(5, TimeUnit.SECONDS)
        js.onEvent(confirmation(4))
        ui {
            check("Default confirmation state is shown after re-registration", callbacks.dialogs.size == 1)
            callbacks.dialogs.single().result.complete(JsDialogResponse.ok())
        }
        await { host.replies().size == 4 }
        ui()
        val reopened = host.replies()[3].reader()
        check("Re-attached dialog corresponds to new request and replies once", reopened.i64() == 4L && reopened.i32() == 0 &&
            host.replies().count { it.reader().i64() == 4L } == 1)

        js.setAsyncHandler { CompletableFuture.completedFuture(JsDialogResponse.ok()) }
            .get(5, TimeUnit.SECONDS)
        js.onEvent(confirmation(5))
        await { host.replies().size == 5 }
        val explicit = host.replies()[4].reader()
        val explicitResult = explicit.i64() == 5L && explicit.i32() == 0
        ui { check("Explicit application handler takes precedence without showing default state", explicitResult && callbacks.dialogs.isEmpty()) }

        js.setAsyncHandler(null).get(5, TimeUnit.SECONDS)
        js.onEvent(confirmation(6))
        ui { callbacks.dialogs.single().result.complete(JsDialogResponse.cancel()) }
        await { host.replies().size == 6 }
        ui()
        val restored = host.replies()[5].reader()
        val restoredResult = restored.i64() == 6L && restored.i32() == 1 &&
            host.replies().count { it.reader().i64() == 6L } == 1
        ui { check("Clearing explicit handler restores default cancel flow", restoredResult && callbacks.dialogs.isEmpty()) }
        println("CHECKS=$checks FAILURES=0")
    } finally {
        ui { callbacks.close() }
        js.close()
        downloads.close()
    }
}
