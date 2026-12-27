package io.vlinx.webview.javafx;

import io.vlinx.webview.callback.HandlerRegistration;
import io.vlinx.webview.menu.ContextMenuItem;
import io.vlinx.webview.menu.ContextMenuRequest;
import io.vlinx.webview.menu.ContextMenus;
import io.vlinx.webview.menu.MenuChoice;
import io.vlinx.webview.ui.Point;
import javafx.application.Platform;
import javafx.geometry.Point2D;
import javafx.scene.control.CheckMenuItem;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.RadioMenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.input.InputEvent;
import javafx.stage.Window;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;

/** Presents the host context menu model on the JavaFX thread; core may revoke in-flight asynchronous results. */
final class DefaultContextMenuPresenter implements AutoCloseable {
    private final ContextMenus service;
    private final Supplier<Window> owner;
    private final Function<Point, Point2D> toScreen;
    private final Set<CompletableFuture<MenuChoice>> pending = ConcurrentHashMap.newKeySet();
    private final Map<CompletableFuture<MenuChoice>, ContextMenu> popups = new ConcurrentHashMap<>();
    private HandlerRegistration registration;
    private volatile boolean attached;
    private Object attachment;

    DefaultContextMenuPresenter(ContextMenus service, Supplier<Window> owner, Function<Point, Point2D> toScreen) {
        this.service = service;
        this.owner = owner;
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

    /** Package-private diagnostic snapshot; menu properties must still be accessed on the JavaFX thread. */
    List<ContextMenu> displayedMenus() { return List.copyOf(popups.values()); }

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
        result.whenComplete((choice, error) -> Platform.runLater(() -> {
            ContextMenu popup = popups.remove(result);
            if (popup != null) popup.hide();
        }));
        Platform.runLater(() -> {
            if (result.isDone()) return;
            if (!attached) { result.cancel(false); return; }
            try {
                Window parent = owner.get();
                Point2D location = toScreen.apply(request.positionInWidget());
                if (parent == null || !parent.isShowing() || location == null) {
                    result.complete(MenuChoice.cancel()); return;
                }
                ContextMenu popup = new ContextMenu();
                int[] modifiers = {0};
                for (ContextMenuItem item : request.menu().items()) add(popup.getItems(), item, result, modifiers);
                if (popup.getItems().isEmpty()) { result.complete(MenuChoice.cancel()); return; }
                popup.setOnHidden(event -> Platform.runLater(() -> result.complete(MenuChoice.cancel())));
                popup.getScene().addEventFilter(InputEvent.ANY, event -> modifiers[0] = FxKeys.modifiersOf(event));
                popups.put(result, popup);
                if (!result.isDone()) popup.show(parent, location.getX(), location.getY());
            } catch (RuntimeException error) { result.completeExceptionally(error); }
        });
        return result;
    }

    private static void add(List<MenuItem> parent, ContextMenuItem item,
                            CompletableFuture<MenuChoice> result, int[] modifiers) {
        if (!item.visible()) return;
        MenuItem view;
        switch (item.type()) {
            case SEPARATOR -> view = new SeparatorMenuItem();
            case ITEM -> view = new MenuItem(item.text());
            case CHECKABLE_ITEM -> {
                CheckMenuItem check = new CheckMenuItem(item.text());
                check.setSelected(item.checked()); view = check;
            }
            case RADIO_ITEM -> {
                RadioMenuItem radio = new RadioMenuItem(item.text());
                radio.setSelected(item.checked()); view = radio;
            }
            case SUB_MENU -> {
                Menu submenu = new Menu(item.text());
                for (ContextMenuItem child : item.items()) add(submenu.getItems(), child, result, modifiers);
                view = submenu;
            }
            default -> { return; }
        }
        applyMnemonic(view, item);
        view.setDisable(!item.enabled());
        if (!item.isSeparator() && !(view instanceof Menu)) {
            view.setOnAction(event -> result.complete(MenuChoice.select(item.commandId(), modifiers[0])));
        }
        parent.add(view);
    }

    private static void applyMnemonic(MenuItem view, ContextMenuItem item) {
        String raw = item.rawText();
        int index = 0;
        int mnemonic = -1;
        for (int i = 0; i < raw.length(); i++) {
            char character = raw.charAt(i);
            if (character == '&') {
                if (i + 1 < raw.length() && raw.charAt(i + 1) == '&') { i++; index++; continue; }
                if (i + 1 < raw.length() && index < item.text().length()
                        && item.text().charAt(index) == raw.charAt(i + 1)) { mnemonic = index; break; }
            } else index++;
        }
        if (mnemonic < 0) { view.setMnemonicParsing(false); return; }
        StringBuilder label = new StringBuilder();
        for (int i = 0; i < item.text().length(); i++) {
            if (i == mnemonic) label.append('_');
            char character = item.text().charAt(i);
            label.append(character);
            if (character == '_') label.append('_');
        }
        view.setText(label.toString());
        view.setMnemonicParsing(true);
    }

    @Override public synchronized void close() {
        attached = false;
        attachment = null;
        if (registration != null) { registration.close(); registration = null; }
        for (CompletableFuture<MenuChoice> result : pending) result.cancel(false);
        if (Platform.isFxApplicationThread()) {
            for (ContextMenu popup : popups.values()) popup.hide();
            popups.clear();
        }
    }
}
