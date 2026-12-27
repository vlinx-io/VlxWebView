package io.vlinx.webview.swt;

import io.vlinx.webview.callback.HandlerRegistration;
import io.vlinx.webview.menu.ContextMenuItem;
import io.vlinx.webview.menu.ContextMenuRequest;
import io.vlinx.webview.menu.ContextMenus;
import io.vlinx.webview.menu.MenuChoice;
import io.vlinx.webview.ui.Point;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.MenuItem;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Consumer;

/** Displays transient popup menus on the SWT Display thread; menu models, commands, and request validity are managed by core. */
final class DefaultContextMenuPresenter implements AutoCloseable {
    private final ContextMenus service;
    private final Control parent;
    private final Display display;
    private final Function<Point, org.eclipse.swt.graphics.Point> toScreen;
    private final Set<CompletableFuture<MenuChoice>> pending = ConcurrentHashMap.newKeySet();
    private final Map<CompletableFuture<MenuChoice>, Menu> popups = new ConcurrentHashMap<>();
    private HandlerRegistration registration;
    private volatile boolean attached;
    private Object attachment;
    private volatile Consumer<String> diagnostics;

    DefaultContextMenuPresenter(ContextMenus service, Control parent,
                                Function<Point, org.eclipse.swt.graphics.Point> toScreen) {
        this.service = service;
        this.parent = parent;
        this.display = parent.getDisplay();
        this.toScreen = toScreen;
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

    /** Package-private diagnostic snapshot; menu widget properties must still be accessed on the Display thread. */
    java.util.List<Menu> displayedMenus() { return java.util.List.copyOf(popups.values()); }

    /** Package-private diagnostic hook for transient resources; unused in production. */
    void observe(Consumer<String> observer) { diagnostics = observer; }

    private void trace(String phase, ContextMenuRequest request, CompletableFuture<MenuChoice> result, Menu popup) {
        Consumer<String> observer = diagnostics;
        if (observer == null) return;
        try {
            String visible = popup == null ? "none" : popup.isDisposed() ? "disposed"
                    : Boolean.toString(popup.isVisible());
            observer.accept("phase=" + phase + " nanos=" + System.nanoTime()
                    + " requestId=" + request.menu().id() + " generation=" + request.targetGeneration()
                    + " done=" + result.isDone() + " cancelled=" + result.isCancelled()
                    + " visible=" + visible + " displayThread=" + (Display.getCurrent() == display));
        } catch (RuntimeException ignored) { }
    }

    private void enqueue(Runnable action, CompletableFuture<MenuChoice> result) {
        if (display.isDisposed()) { result.cancel(false); return; }
        try { display.asyncExec(action); }
        catch (org.eclipse.swt.SWTException error) { result.completeExceptionally(error); }
    }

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
        trace("requested", request, result, null);
        result.whenComplete((choice, error) -> {
            if (display.isDisposed()) { popups.remove(result); return; }
            enqueue(() -> {
                Menu popup = popups.remove(result);
                trace("completed_cleanup", request, result, popup);
                hideAndDispose(popup);
            }, result);
        });
        enqueue(() -> {
            trace("ui_enter", request, result, null);
            if (result.isDone()) return;
            if (!attached || parent.isDisposed() || !parent.isVisible()) {
                result.complete(MenuChoice.cancel()); return;
            }
            try {
                Menu popup = new Menu(parent.getShell(), SWT.POP_UP | SWT.NO_RADIO_GROUP);
                popups.put(result, popup);
                popup.addListener(SWT.Show, event -> trace("show", request, result, popup));
                popup.addListener(SWT.Dispose, event -> trace("dispose", request, result, popup));
                for (ContextMenuItem item : request.menu().items()) add(popup, item, result);
                if (popup.getItemCount() == 0) { result.complete(MenuChoice.cancel()); return; }
                popup.addListener(SWT.Hide, event -> {
                    trace("hide", request, result, popup);
                    enqueue(() -> {
                        trace("hide_deferred", request, result, popup);
                        result.complete(MenuChoice.cancel());
                    }, result);
                });
                org.eclipse.swt.graphics.Point location = toScreen.apply(request.positionInWidget());
                if (location == null) { result.complete(MenuChoice.cancel()); return; }
                popup.setLocation(location);
                if (!result.isDone()) {
                    popup.setVisible(true);
                    trace("after_show_request", request, result, popup);
                }
            } catch (RuntimeException error) { result.completeExceptionally(error); }
        }, result);
        return result;
    }

    /** Dismisses menu queuing and native tracking before disposing the widget; must run on the Display thread. */
    private static void hideAndDispose(Menu popup) {
        if (popup == null || popup.isDisposed()) return;
        popup.setVisible(false);
        if (!popup.isDisposed()) popup.dispose();
    }

    private static void add(Menu parent, ContextMenuItem item, CompletableFuture<MenuChoice> result) {
        if (!item.visible()) return;
        int style = switch (item.type()) {
            case ITEM -> SWT.PUSH;
            case CHECKABLE_ITEM -> SWT.CHECK;
            case RADIO_ITEM -> SWT.RADIO;
            case SEPARATOR -> SWT.SEPARATOR;
            case SUB_MENU -> SWT.CASCADE;
            default -> -1;
        };
        if (style == -1) return;
        MenuItem view = new MenuItem(parent, style);
        if (item.isSeparator()) return;
        // SWT uses '&' for mnemonics, matching the raw text provided by the host.
        view.setText(item.rawText());
        view.setEnabled(item.enabled());
        if (style == SWT.CHECK || style == SWT.RADIO) view.setSelection(item.checked());
        if (style == SWT.CASCADE) {
            Menu submenu = new Menu(parent.getShell(), SWT.DROP_DOWN | SWT.NO_RADIO_GROUP);
            view.setMenu(submenu);
            for (ContextMenuItem child : item.items()) add(submenu, child, result);
        } else {
            view.addListener(SWT.Selection, event -> result.complete(
                    MenuChoice.select(item.commandId(), SwtKeys.modifiersOf(event.stateMask))));
        }
    }

    @Override public synchronized void close() {
        attached = false;
        attachment = null;
        if (registration != null) { registration.close(); registration = null; }
        for (CompletableFuture<MenuChoice> result : pending) result.cancel(false);
        if (Display.getCurrent() == display) {
            for (Menu popup : popups.values()) hideAndDispose(popup);
            popups.clear();
        }
        if (display.isDisposed()) popups.clear();
    }
}
