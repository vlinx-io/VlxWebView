package io.vlinx.webview.swing;

import io.vlinx.webview.EventModifiers;
import io.vlinx.webview.callback.HandlerRegistration;
import io.vlinx.webview.menu.ContextMenuItem;
import io.vlinx.webview.menu.ContextMenuRequest;
import io.vlinx.webview.menu.ContextMenus;
import io.vlinx.webview.menu.MenuChoice;
import io.vlinx.webview.ui.Point;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.JRadioButtonMenuItem;
import javax.swing.SwingUtilities;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;
import java.awt.Component;
import java.awt.event.ActionEvent;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/** Presents the host context menu model; request identity, handler precedence, and revocation are managed by core. */
final class DefaultContextMenuPresenter implements AutoCloseable {
    private final ContextMenus service;
    private final Component parent;
    private final Function<Point, java.awt.Point> toComponent;
    private final Set<CompletableFuture<MenuChoice>> pending = ConcurrentHashMap.newKeySet();
    private final Map<CompletableFuture<MenuChoice>, JPopupMenu> popups = new ConcurrentHashMap<>();
    private HandlerRegistration registration;
    private volatile boolean attached;
    private Object attachment;

    DefaultContextMenuPresenter(ContextMenus service, Component parent,
                                Function<Point, java.awt.Point> toComponent) {
        this.service = service;
        this.parent = parent;
        this.toComponent = toComponent;
    }

    synchronized void attach() {
        if (registration != null) return;
        attached = true;
        Object currentAttachment = attachment = new Object();
        registration = service.registerDefaultHandler(this, request -> show(request, currentAttachment));
    }

    synchronized CompletableFuture<Void> ready() {
        return registration == null ? CompletableFuture.completedFuture(null) : registration.ready();
    }

    /** Package-private diagnostic snapshot; menu properties must still be read on the EDT. */
    java.util.List<JPopupMenu> displayedMenus() { return java.util.List.copyOf(popups.values()); }

    private synchronized CompletableFuture<MenuChoice> request(Object expectedAttachment) {
        CompletableFuture<MenuChoice> result = new CompletableFuture<>();
        if (!attached || expectedAttachment != attachment) {
            result.cancel(false);
            return result;
        }
        pending.add(result);
        result.whenComplete((choice, error) -> pending.remove(result));
        return result;
    }

    private CompletableFuture<MenuChoice> show(ContextMenuRequest request, Object expectedAttachment) {
        CompletableFuture<MenuChoice> result = request(expectedAttachment);
        if (result.isDone()) return result;
        result.whenComplete((choice, error) -> SwingUtilities.invokeLater(() -> {
            JPopupMenu popup = popups.remove(result);
            if (popup != null) popup.setVisible(false);
        }));
        SwingUtilities.invokeLater(() -> {
            if (result.isDone()) return;
            if (!attached || !parent.isShowing()) { result.complete(MenuChoice.cancel()); return; }
            try {
                JPopupMenu popup = new JPopupMenu();
                for (ContextMenuItem item : request.menu().items()) add(popup, item, result);
                if (popup.getComponentCount() == 0) { result.complete(MenuChoice.cancel()); return; }
                popup.addPopupMenuListener(new PopupMenuListener() {
                    public void popupMenuWillBecomeVisible(PopupMenuEvent event) { }
                    public void popupMenuWillBecomeInvisible(PopupMenuEvent event) { dismiss(); }
                    public void popupMenuCanceled(PopupMenuEvent event) { dismiss(); }
                    private void dismiss() {
                        // The hide notification may arrive before ActionEvent; defer cancellation check to the next EDT turn.
                        SwingUtilities.invokeLater(() -> result.complete(MenuChoice.cancel()));
                    }
                });
                java.awt.Point location = toComponent.apply(request.positionInWidget());
                if (location == null) { result.complete(MenuChoice.cancel()); return; }
                popups.put(result, popup);
                if (!result.isDone()) popup.show(parent, location.x, location.y);
            } catch (RuntimeException error) { result.completeExceptionally(error); }
        });
        return result;
    }

    private static void add(JPopupMenu parent, ContextMenuItem item, CompletableFuture<MenuChoice> result) {
        if (!item.visible()) return;
        if (item.isSeparator()) { parent.addSeparator(); return; }
        JMenuItem view = switch (item.type()) {
            case ITEM -> new JMenuItem(item.text());
            case CHECKABLE_ITEM -> new JCheckBoxMenuItem(item.text(), item.checked());
            case RADIO_ITEM -> new JRadioButtonMenuItem(item.text(), item.checked());
            case SUB_MENU -> new JMenu(item.text());
            default -> null;
        };
        if (view == null) return;
        applyMnemonic(view, item);
        view.setEnabled(item.enabled());
        if (view instanceof JMenu submenu) {
            for (ContextMenuItem child : item.items()) add(submenu.getPopupMenu(), child, result);
        } else {
            view.addActionListener(event -> result.complete(MenuChoice.select(item.commandId(), modifiers(event))));
        }
        parent.add(view);
    }

    private static void applyMnemonic(JMenuItem view, ContextMenuItem item) {
        String raw = item.rawText();
        int index = 0;
        for (int i = 0; i < raw.length(); i++) {
            char character = raw.charAt(i);
            if (character == '&') {
                if (i + 1 < raw.length() && raw.charAt(i + 1) == '&') { i++; index++; continue; }
                if (i + 1 < raw.length() && index < item.text().length()
                        && item.text().charAt(index) == raw.charAt(i + 1)) {
                    view.setMnemonic(raw.charAt(i + 1));
                    view.setDisplayedMnemonicIndex(index);
                    return;
                }
            } else index++;
        }
    }

    private static int modifiers(ActionEvent event) {
        int value = event.getModifiers();
        int result = EventModifiers.NONE;
        if ((value & ActionEvent.SHIFT_MASK) != 0) result |= EventModifiers.SHIFT;
        if ((value & ActionEvent.CTRL_MASK) != 0) result |= EventModifiers.CONTROL;
        if ((value & ActionEvent.ALT_MASK) != 0) result |= EventModifiers.ALT;
        if ((value & ActionEvent.META_MASK) != 0) result |= EventModifiers.COMMAND;
        return result;
    }

    @Override public synchronized void close() {
        attached = false;
        attachment = null;
        if (registration != null) { registration.close(); registration = null; }
        for (CompletableFuture<MenuChoice> result : pending) result.cancel(false);
        if (SwingUtilities.isEventDispatchThread()) {
            for (JPopupMenu popup : popups.values()) popup.setVisible(false);
            popups.clear();
        }
    }
}
