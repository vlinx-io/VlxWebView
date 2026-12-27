package io.vlinx.webview.compose

import io.vlinx.webview.EventModifiers
import io.vlinx.webview.callback.HandlerRegistration
import io.vlinx.webview.menu.ContextMenuItem
import io.vlinx.webview.menu.ContextMenuItemType
import io.vlinx.webview.menu.ContextMenuRequest
import io.vlinx.webview.menu.ContextMenus
import io.vlinx.webview.menu.MenuChoice
import io.vlinx.webview.ui.Point
import java.awt.Component
import java.awt.EventQueue
import java.awt.event.ActionEvent
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import javax.swing.JCheckBoxMenuItem
import javax.swing.JMenu
import javax.swing.JMenuItem
import javax.swing.JPopupMenu
import javax.swing.JRadioButtonMenuItem
import javax.swing.event.PopupMenuEvent
import javax.swing.event.PopupMenuListener

/** Displays context menus using the Desktop AWT window context while core services own model state and request validity. */
internal class DefaultContextMenuPresenter(
    private val service: ContextMenus,
    private val anchor: () -> Component?,
    private val toComponent: (Point) -> java.awt.Point?,
) : AutoCloseable {
    private val pending = ConcurrentHashMap.newKeySet<CompletableFuture<MenuChoice>>()
    private val popups = ConcurrentHashMap<CompletableFuture<MenuChoice>, JPopupMenu>()
    private var registration: HandlerRegistration? = null
    private var attachment: Any? = null
    @Volatile private var attached = false
    @Volatile private var diagnostics: ((String) -> Unit)? = null

    @Synchronized fun attach() {
        if (registration != null) return
        attached = true
        val currentAttachment = Any().also { attachment = it }
        registration = service.registerDefaultHandler(this) { show(it, currentAttachment) }
    }

    @Synchronized fun ready(): CompletableFuture<Void> =
        registration?.ready() ?: CompletableFuture.completedFuture(null)

    /** Package-internal diagnostic snapshot; menu properties must still be accessed on the EDT. */
    fun displayedMenus(): List<JPopupMenu> = popups.values.toList()

    /** Package-internal diagnostic observer for transient popup lifecycle; unused in production. */
    fun observe(observer: ((String) -> Unit)?) { diagnostics = observer }

    private fun trace(phase: String, request: ContextMenuRequest,
                      result: CompletableFuture<MenuChoice>, popup: JPopupMenu?) {
        val observer = diagnostics ?: return
        try {
            observer("phase=$phase nanos=${System.nanoTime()} requestId=${request.menu().id()} " +
                "generation=${request.targetGeneration()} done=${result.isDone} cancelled=${result.isCancelled} " +
                "visible=${popup?.isVisible} displayable=${popup?.isDisplayable} edt=${EventQueue.isDispatchThread()}")
        } catch (_: RuntimeException) { }
    }

    @Synchronized
    private fun request(expectedAttachment: Any): CompletableFuture<MenuChoice> {
        val result = CompletableFuture<MenuChoice>()
        if (!attached || attachment !== expectedAttachment) {
            result.cancel(false)
            return result
        }
        pending.add(result)
        result.whenComplete { _, _ -> pending.remove(result) }
        return result
    }

    private fun show(request: ContextMenuRequest, expectedAttachment: Any): CompletableFuture<MenuChoice> {
        val result = request(expectedAttachment)
        if (result.isDone) return result
        trace("requested", request, result, null)
        result.whenComplete { _, _ ->
            EventQueue.invokeLater {
                val popup = popups.remove(result)
                trace("completed_cleanup", request, result, popup)
                popup?.isVisible = false
            }
        }
        EventQueue.invokeLater {
            trace("ui_enter", request, result, null)
            if (result.isDone) return@invokeLater
            if (!attached) { result.cancel(false); return@invokeLater }
            try {
                val parent = anchor()
                val location = toComponent(request.positionInWidget())
                if (parent == null || !parent.isShowing || location == null) {
                    result.complete(MenuChoice.cancel()); return@invokeLater
                }
                val popup = JPopupMenu()
                request.menu().items().forEach { add(popup, it, result) }
                if (popup.componentCount == 0) {
                    result.complete(MenuChoice.cancel()); return@invokeLater
                }
                popup.addPopupMenuListener(object : PopupMenuListener {
                    override fun popupMenuWillBecomeVisible(event: PopupMenuEvent) {
                        trace("visible", request, result, popup)
                    }
                    override fun popupMenuWillBecomeInvisible(event: PopupMenuEvent) {
                        trace("invisible", request, result, popup)
                        dismiss()
                    }
                    override fun popupMenuCanceled(event: PopupMenuEvent) {
                        trace("cancelled_event", request, result, popup)
                        dismiss()
                    }
                    private fun dismiss() {
                        // Popup hide notifications may fire before ActionEvent; defer cancellation to the next EDT turn.
                        EventQueue.invokeLater {
                            trace("hide_deferred", request, result, popup)
                            result.complete(MenuChoice.cancel())
                        }
                    }
                })
                popups[result] = popup
                if (!result.isDone) {
                    popup.show(parent, location.x, location.y)
                    trace("after_show_request", request, result, popup)
                }
            } catch (error: RuntimeException) { result.completeExceptionally(error) }
        }
        return result
    }

    private fun add(parent: JPopupMenu, item: ContextMenuItem, result: CompletableFuture<MenuChoice>) {
        if (!item.visible()) return
        if (item.isSeparator) { parent.addSeparator(); return }
        val view: JMenuItem = when (item.type()) {
            ContextMenuItemType.ITEM -> JMenuItem(item.text())
            ContextMenuItemType.CHECKABLE_ITEM -> JCheckBoxMenuItem(item.text(), item.checked())
            ContextMenuItemType.RADIO_ITEM -> JRadioButtonMenuItem(item.text(), item.checked())
            ContextMenuItemType.SUB_MENU -> JMenu(item.text())
            else -> return
        }
        applyMnemonic(view, item)
        view.isEnabled = item.enabled()
        if (view is JMenu) item.items().forEach { add(view.popupMenu, it, result) }
        else view.addActionListener { result.complete(MenuChoice.select(item.commandId(), modifiers(it))) }
        parent.add(view)
    }

    private fun applyMnemonic(view: JMenuItem, item: ContextMenuItem) {
        val raw = item.rawText()
        var index = 0
        var i = 0
        while (i < raw.length) {
            if (raw[i] == '&') {
                if (i + 1 < raw.length && raw[i + 1] == '&') { i += 2; index++; continue }
                if (i + 1 < raw.length && index < item.text().length && item.text()[index] == raw[i + 1]) {
                    view.mnemonic = raw[i + 1].code
                    view.displayedMnemonicIndex = index
                    return
                }
            } else index++
            i++
        }
    }

    private fun modifiers(event: ActionEvent): Int {
        val value = event.modifiers
        var result = EventModifiers.NONE
        if (value and ActionEvent.SHIFT_MASK != 0) result = result or EventModifiers.SHIFT
        if (value and ActionEvent.CTRL_MASK != 0) result = result or EventModifiers.CONTROL
        if (value and ActionEvent.ALT_MASK != 0) result = result or EventModifiers.ALT
        if (value and ActionEvent.META_MASK != 0) result = result or EventModifiers.COMMAND
        return result
    }

    @Synchronized override fun close() {
        attached = false
        attachment = null
        registration?.close()
        registration = null
        pending.toList().forEach { it.cancel(false) }
        if (EventQueue.isDispatchThread()) {
            popups.values.forEach { it.isVisible = false }
            popups.clear()
        }
    }
}
