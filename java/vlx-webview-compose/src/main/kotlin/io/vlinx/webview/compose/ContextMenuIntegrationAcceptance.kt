package io.vlinx.webview.compose

import io.vlinx.webview.EventModifiers
import io.vlinx.webview.menu.ContextMenus
import io.vlinx.webview.menu.MenuChoice
import io.vlinx.webview.protocol.BodyWriter
import io.vlinx.webview.protocol.HostChannel
import io.vlinx.webview.protocol.Message
import io.vlinx.webview.protocol.MessageType
import java.awt.EventQueue
import java.awt.GraphicsEnvironment
import java.awt.event.ActionEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.swing.JCheckBoxMenuItem
import javax.swing.JFrame
import javax.swing.JMenu
import javax.swing.JMenuItem
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.JRadioButtonMenuItem

/** Internal integration test for Compose's default context menu presenter against a simulated host channel. */
object ContextMenuIntegrationAcceptance {
    private var checks = 0
    private class Host : HostChannel {
        val sent = CopyOnWriteArrayList<Message>()
        @Volatile var generation = 0L
        override fun send(type: Int, body: ByteArray): CompletableFuture<Message> {
            sent.add(Message(type, 1, body))
            val ack = if (type == MessageType.MENU_CONFIG_V2) BodyWriter().i64(++generation).toBytes() else byteArrayOf()
            return CompletableFuture.completedFuture(Message(MessageType.OK, 1, ack))
        }
        fun replies() = sent.filter { it.type() == MessageType.MENU_RESULT }
    }
    private fun item(body: BodyWriter, command: Int, text: String, type: Int,
                     enabled: Boolean, checked: Boolean, visible: Boolean, children: Int) {
        body.i32(command).string(text).i32(type).u8(if (enabled) 1 else 0).u8(if (checked) 1 else 0)
            .u8(if (visible) 1 else 0).i32(children)
    }
    private fun model(id: Long, generation: Long): Message {
        val body = BodyWriter().i64(id).i32(7)
        item(body, 101, "&Open_\u6587", 1, true, false, true, 0)
        item(body, 102, "&Check", 2, true, true, true, 0)
        item(body, 103, "&Option", 3, true, true, true, 0)
        item(body, -1, "", 4, false, false, true, 0)
        item(body, 104, "&More", 5, true, false, true, 1)
        item(body, 105, "Subitem", 1, true, false, true, 0)
        item(body, 106, "Hidden", 1, true, false, false, 0)
        item(body, 107, "Disabled", 1, false, false, true, 0)
        return Message.event(MessageType.CONTEXT_MENU_MODEL, body.i64(generation).i32(37).i32(51).toBytes())
    }
    /** Captures the core-selected default registration to test races where close occurs between selection and invocation. */
    @Suppress("UNCHECKED_CAST")
    private fun registeredMenu(service: ContextMenus): java.util.function.Function<
            io.vlinx.webview.menu.ContextMenuRequest, java.util.concurrent.CompletionStage<MenuChoice>> {
        val state = ContextMenus::class.java.getDeclaredField("state").apply { isAccessible = true }.get(service)
        val entries = state.javaClass.getDeclaredField("defaults").apply { isAccessible = true }.get(state) as List<*>
        val entry = entries.first()!!
        return entry.javaClass.getDeclaredField("requestHandler").apply { isAccessible = true }.get(entry)
            as java.util.function.Function<io.vlinx.webview.menu.ContextMenuRequest,
                java.util.concurrent.CompletionStage<MenuChoice>>
    }
    private fun checkRevoked(label: String, handler: java.util.function.Function<
            io.vlinx.webview.menu.ContextMenuRequest, java.util.concurrent.CompletionStage<MenuChoice>>) {
        val result = handler.apply(io.vlinx.webview.menu.ContextMenuRequest(
            io.vlinx.webview.menu.ContextMenu(99, emptyList()), 1,
            io.vlinx.webview.ui.Point.of(0, 0))).toCompletableFuture()
        try { check(label, result.isCancelled) }
        finally { result.cancel(false) }
    }
    private fun check(name: String, passed: Boolean) {
        if (!passed) throw AssertionError(name)
        checks++; println("PASS $name")
    }
    private fun <T> ui(action: () -> T): T {
        if (EventQueue.isDispatchThread()) return action()
        val result = CompletableFuture<T>()
        EventQueue.invokeAndWait {
            try { result.complete(action()) } catch (error: Throwable) { result.completeExceptionally(error) }
        }
        return result.get(5, TimeUnit.SECONDS)
    }
    private fun await(condition: () -> Boolean) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condition() && System.nanoTime() < until) Thread.sleep(10)
        if (!condition()) throw AssertionError("Timed out waiting for condition")
    }
    private fun menu(presenter: DefaultContextMenuPresenter) = ui { presenter.displayedMenus().firstOrNull { it.isVisible } }
    private fun reply(message: Message, id: Long, command: Int, modifiers: Int, generation: Long): Boolean {
        val body = message.reader()
        return body.i64() == id && body.i32() == command && body.i32() == modifiers && body.i64() == generation && body.remaining() == 0
    }
    private fun select(item: JMenuItem, modifiers: Int) {
        val event = ActionEvent(item, ActionEvent.ACTION_PERFORMED, "Internal menu selection", 0, modifiers)
        item.actionListeners.forEach { it.actionPerformed(event) }
    }
    private fun diagnostics(host: Host, events: List<String>) {
        println("MENU_DIAGNOSTIC replyCount=${host.replies().size} generation=${host.generation}")
        host.replies().forEach { message ->
            val body = message.reader()
            println("MENU_DIAGNOSTIC reply requestId=${body.i64()} commandId=${body.i32()} " +
                "modifiers=${body.i32()} generation=${body.i64()}")
        }
        events.forEach { println("MENU_DIAGNOSTIC $it") }
    }
    @JvmStatic fun main(args: Array<String>) {
        val host = Host()
        val service = ContextMenus(host)
        val events = CopyOnWriteArrayList<String>()
        val anchor = ui { JPanel() }
        val window = ui {
            JFrame("Compose Context Menu Integration").apply {
                setSize(480, 300)
                contentPane = anchor
                addWindowListener(object : WindowAdapter() {
                    override fun windowActivated(event: WindowEvent) {
                        events.add("window_activated focused=$isFocused active=$isActive")
                    }
                    override fun windowDeactivated(event: WindowEvent) {
                        events.add("window_deactivated focused=$isFocused active=$isActive")
                    }
                })
                val environment = GraphicsEnvironment.getLocalGraphicsEnvironment()
                val primary = environment.defaultScreenDevice
                val bounds = (environment.screenDevices.firstOrNull { it != primary } ?: primary).defaultConfiguration.bounds
                setLocation(bounds.x + 60, bounds.y + 60)
                isVisible = true
            }
        }
        val supplied = AtomicReference<io.vlinx.webview.ui.Point>()
        val presenter = DefaultContextMenuPresenter(service, { anchor }) { point ->
            supplied.set(point)
            java.awt.Point(point.x(), point.y())
        }
        presenter.observe { if (events.size < 128) events.add(it) }
        try {
            // Wait for the AWT host frame to finish activation so initial focus transitions do not dismiss the first popup menu.
            ui { window.toFront(); window.requestFocus() }
            await { ui { window.isFocused && window.isActive && anchor.isShowing } }
            events.add(ui { "window_ready focused=${window.isFocused} active=${window.isActive} anchorShowing=${anchor.isShowing}" })
            ui { presenter.attach() }; presenter.ready().get(5, TimeUnit.SECONDS)
            check("Default menu host registration confirmed", host.generation > 0 && service.isModelProvided)
            val oldHandler = registeredMenu(service)
            val firstGeneration = host.generation
            CompletableFuture.runAsync { service.onEvent(model(1, firstGeneration)) }.get(2, TimeUnit.SECONDS)
            check("Callback dispatch returns while menu awaits selection", host.replies().isEmpty())
            await { menu(presenter) != null }
            val first = menu(presenter)!!
            ui {
                check("Widget coordinates passed to display converter", supplied.get().x() == 37 && supplied.get().y() == 51)
                check("Invisible items omitted while preserving order", first.componentCount == 6 && (first.getComponent(0) as JMenuItem).text == "Open_\u6587")
                check("Enabled and checked states reflect host model", !first.getComponent(5).isEnabled &&
                    (first.getComponent(1) as JCheckBoxMenuItem).isSelected && (first.getComponent(2) as JRadioButtonMenuItem).isSelected)
                check("Submenu and separator preserved", first.getComponent(3) is JPopupMenu.Separator && (first.getComponent(4) as JMenu).itemCount == 1)
                check("Mnemonic preserves literal underscore and Unicode", (first.getComponent(0) as JMenuItem).mnemonic == 'O'.code &&
                    (first.getComponent(0) as JMenuItem).displayedMnemonicIndex == 0)
                select((first.getComponent(4) as JMenu).getItem(0), ActionEvent.SHIFT_MASK)
            }
            await { host.replies().size == 1 }; await { menu(presenter) == null }
            check("Selection preserves request, command, modifiers, and target generation", reply(host.replies()[0], 1, 105, EventModifiers.SHIFT, firstGeneration))
            ui {}; check("Hiding after selection does not append cancel reply", host.replies().size == 1)
            service.onEvent(model(2, host.generation)); await { menu(presenter) != null }
            val late = ui { menu(presenter)!!.getComponent(0) as JMenuItem }
            service.invalidate(2, host.generation); await { menu(presenter) == null }
            ui { select(late, 0) }; check("Late selection after host invalidation sends no reply", host.replies().size == 1)
            val cancelGeneration = host.generation
            service.onEvent(model(3, cancelGeneration)); await { menu(presenter) != null }
            ui {
                println("MENU_DIAGNOSTIC beforeHide replyCount=${host.replies().size}")
                menu(presenter)!!.isVisible = false
                println("MENU_DIAGNOSTIC afterHide replyCount=${host.replies().size}")
            }; await { host.replies().size == 2 }
            check("Hiding menu sends a single cancel reply for that request", reply(host.replies()[1], 3, -1, 0, cancelGeneration))
            service.setAsyncRequestHandler { CompletableFuture.completedFuture(MenuChoice.select(105)) }.get(5, TimeUnit.SECONDS)
            val explicitGeneration = host.generation
            service.onEvent(model(4, explicitGeneration)); await { host.replies().size == 3 }
            check("Explicit handler takes precedence without showing default menu", menu(presenter) == null && reply(host.replies()[2], 4, 105, 0, explicitGeneration))
            service.setAsyncRequestHandler(null).get(5, TimeUnit.SECONDS)
            val closeGeneration = host.generation
            service.onEvent(model(5, closeGeneration)); await { menu(presenter) != null }
            ui { presenter.close() }; await { host.replies().size == 4 }; await { menu(presenter) == null }
            check("Closing registration after restoring default cancels in-flight menu", reply(host.replies()[3], 5, -1, 0, closeGeneration))
            ui { presenter.close() }; check("Repeated close sends no extra replies", host.replies().size == 4)
            ui { checkRevoked("Old menu handler cancels immediately after close", oldHandler) }
            ui { presenter.attach() }; presenter.ready().get(5, TimeUnit.SECONDS)
            ui { checkRevoked("Old menu registration remains cancelled after re-attach", oldHandler) }
            val reopenGeneration = host.generation
            service.onEvent(model(6, reopenGeneration)); await { menu(presenter) != null }
            check("Menu displays again after re-registration", menu(presenter) != null)
            ui { select(menu(presenter)!!.getComponent(0) as JMenuItem, 0) }
            await { host.replies().size == 5 }; await { menu(presenter) == null }
            check("Selection on recreated menu attributes only to new request", reply(host.replies()[4], 6, 101, 0, reopenGeneration))
            val queuedGeneration = host.generation
            ui { service.onEvent(model(7, queuedGeneration)); presenter.close() }
            await { host.replies().size == 6 }; ui {}
            check("Close revokes unshown queued menu and releases popup widgets", menu(presenter) == null && ui { presenter.displayedMenus().isEmpty() }
                && reply(host.replies()[5], 7, -1, 0, queuedGeneration))
            diagnostics(host, events)
            println("CHECKS=$checks FAILURES=0")
        } catch (error: Throwable) {
            events.add(ui { "window_failure focused=${window.isFocused} active=${window.isActive} anchorShowing=${anchor.isShowing}" })
            diagnostics(host, events)
            println("CHECKS=$checks FAILURES=1"); throw error
        }
        finally { ui { presenter.close(); window.dispose() }; service.close() }
    }
}
