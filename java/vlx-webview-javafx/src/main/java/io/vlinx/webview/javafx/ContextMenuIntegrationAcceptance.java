package io.vlinx.webview.javafx;

import io.vlinx.webview.EventModifiers;
import io.vlinx.webview.menu.ContextMenus;
import io.vlinx.webview.menu.MenuChoice;
import io.vlinx.webview.protocol.BodyWriter;
import io.vlinx.webview.protocol.HostChannel;
import io.vlinx.webview.protocol.Message;
import io.vlinx.webview.protocol.MessageType;
import javafx.application.Platform;
import javafx.event.Event;
import javafx.scene.Scene;
import javafx.scene.control.CheckMenuItem;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.RadioMenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.Pane;
import javafx.stage.Screen;
import javafx.stage.Stage;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Internal integration from a fake host channel to real JavaFX context menus without launching a browser or synthesizing OS input. */
public final class ContextMenuIntegrationAcceptance {
    private static int checks;
    private static final class Host implements HostChannel {
        final List<Message> sent = new CopyOnWriteArrayList<>();
        volatile long generation;
        public CompletableFuture<Message> send(int type, byte[] body) {
            sent.add(new Message(type, 1, body));
            byte[] ack = type == MessageType.MENU_CONFIG_V2 ? new BodyWriter().i64(++generation).toBytes() : new byte[0];
            return CompletableFuture.completedFuture(new Message(MessageType.OK, 1, ack));
        }
        List<Message> replies() { return sent.stream().filter(m -> m.type() == MessageType.MENU_RESULT).toList(); }
    }
    private static void item(BodyWriter body, int command, String text, int type,
                             boolean enabled, boolean checked, boolean visible, int children) {
        body.i32(command).string(text).i32(type).u8(enabled ? 1 : 0).u8(checked ? 1 : 0)
                .u8(visible ? 1 : 0).i32(children);
    }
    private static Message model(long id, long generation) {
        BodyWriter body = new BodyWriter().i64(id).i32(7);
        item(body, 101, "&Open_\u6587", 1, true, false, true, 0);
        item(body, 102, "&Check", 2, true, true, true, 0);
        item(body, 103, "&Option", 3, true, true, true, 0);
        item(body, -1, "", 4, false, false, true, 0);
        item(body, 104, "&More", 5, true, false, true, 1);
        item(body, 105, "Subitem", 1, true, false, true, 0);
        item(body, 106, "Hidden", 1, true, false, false, 0);
        item(body, 107, "Disabled", 1, false, false, true, 0);
        return Message.event(MessageType.CONTEXT_MENU_MODEL, body.i64(generation).i32(37).i32(51).toBytes());
    }
    /** Captures the core-selected registration to cover close races between handler selection and invocation. */
    @SuppressWarnings("unchecked")
    private static java.util.function.Function<io.vlinx.webview.menu.ContextMenuRequest,
            java.util.concurrent.CompletionStage<MenuChoice>> registeredMenu(ContextMenus service) throws Exception {
        var stateField = ContextMenus.class.getDeclaredField("state");
        stateField.setAccessible(true);
        Object state = stateField.get(service);
        var defaultsField = state.getClass().getDeclaredField("defaults");
        defaultsField.setAccessible(true);
        Object entry = ((List<?>) defaultsField.get(state)).get(0);
        var handlerField = entry.getClass().getDeclaredField("requestHandler");
        handlerField.setAccessible(true);
        return (java.util.function.Function<io.vlinx.webview.menu.ContextMenuRequest,
                java.util.concurrent.CompletionStage<MenuChoice>>) handlerField.get(entry);
    }
    private static void checkRevoked(String label, java.util.function.Function<
            io.vlinx.webview.menu.ContextMenuRequest, java.util.concurrent.CompletionStage<MenuChoice>> handler) {
        var result = handler.apply(new io.vlinx.webview.menu.ContextMenuRequest(
                new io.vlinx.webview.menu.ContextMenu(99, List.of()), 1,
                io.vlinx.webview.ui.Point.of(0, 0))).toCompletableFuture();
        try { check(label, result.isCancelled()); }
        finally { result.cancel(false); }
    }
    private static void check(String name, boolean passed) {
        if (!passed) throw new AssertionError(name);
        checks++; System.out.println("PASS " + name);
    }
    private static <T> T ui(Supplier<T> action) throws Exception {
        if (Platform.isFxApplicationThread()) return action.get();
        CompletableFuture<T> value = new CompletableFuture<>();
        Platform.runLater(() -> { try { value.complete(action.get()); } catch (Throwable error) { value.completeExceptionally(error); } });
        return value.get(5, TimeUnit.SECONDS);
    }
    private static void await(BooleanSupplier condition) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < until) Thread.sleep(10);
        if (!condition.getAsBoolean()) throw new AssertionError("Timed out waiting for condition");
    }
    private static ContextMenu menu(DefaultContextMenuPresenter presenter) throws Exception {
        return ui(() -> presenter.displayedMenus().stream().filter(ContextMenu::isShowing).findFirst().orElse(null));
    }
    private static boolean showing(DefaultContextMenuPresenter presenter) {
        try { return menu(presenter) != null; } catch (Exception error) { throw new IllegalStateException(error); }
    }
    private static boolean reply(Message message, long id, int command, int modifiers, long generation) {
        var body = message.reader();
        return body.i64() == id && body.i32() == command && body.i32() == modifiers
                && body.i64() == generation && body.remaining() == 0;
    }
    public static void main(String[] args) throws Exception {
        CompletableFuture<Void> started = new CompletableFuture<>();
        Platform.startup(() -> { Platform.setImplicitExit(false); started.complete(null); });
        started.get(5, TimeUnit.SECONDS);
        Host host = new Host(); ContextMenus service = new ContextMenus(host);
        Pane anchor = new Pane();
        Stage window = ui(() -> {
            Stage stage = new Stage(); stage.setTitle("JavaFX Context Menu Internal Integration"); stage.setScene(new Scene(anchor, 480, 300));
            Screen target = Screen.getScreens().stream().filter(screen -> screen != Screen.getPrimary())
                    .findFirst().orElse(Screen.getPrimary());
            stage.setX(target.getVisualBounds().getMinX() + 60); stage.setY(target.getVisualBounds().getMinY() + 60);
            stage.show(); return stage;
        });
        AtomicReference<io.vlinx.webview.ui.Point> supplied = new AtomicReference<>();
        DefaultContextMenuPresenter presenter = new DefaultContextMenuPresenter(service, () -> window, point -> {
            supplied.set(point); return anchor.localToScreen(point.x(), point.y());
        });
        try {
            ui(() -> { presenter.attach(); return null; }); presenter.ready().get(5, TimeUnit.SECONDS);
            check("Default context menu host registration confirmed", host.generation > 0 && service.isModelProvided());
            var oldHandler = registeredMenu(service);
            long firstGeneration = host.generation;
            CompletableFuture.runAsync(() -> service.onEvent(model(1, firstGeneration))).get(2, TimeUnit.SECONDS);
            check("Callback dispatch returns while menu choice is pending", host.replies().isEmpty());
            await(() -> showing(presenter)); ContextMenu first = menu(presenter);
            ui(() -> {
                check("Widget coordinates passed to screen conversion", supplied.get().x() == 37 && supplied.get().y() == 51);
                check("Invisible items omitted while preserving order", first.getItems().size() == 6 && first.getItems().get(0).getText().equals("_Open__\u6587"));
                check("Disabled and checked states preserved from host", first.getItems().get(5).isDisable()
                        && ((CheckMenuItem) first.getItems().get(1)).isSelected()
                        && ((RadioMenuItem) first.getItems().get(2)).isSelected());
                check("Submenu and separator preserved", first.getItems().get(3) instanceof SeparatorMenuItem
                        && ((Menu) first.getItems().get(4)).getItems().size() == 1);
                check("Mnemonic preserves literal underscore and Unicode", first.getItems().get(0).isMnemonicParsing()
                        && first.getItems().get(0).getText().equals("_Open__\u6587"));
                Event.fireEvent(first.getScene(), new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.SHIFT,
                        true, false, false, false));
                ((Menu) first.getItems().get(4)).getItems().get(0).fire(); return null;
            });
            await(() -> host.replies().size() == 1); await(() -> !showing(presenter));
            check("Selection preserves request, command, modifiers, and target generation", reply(host.replies().get(0), 1, 105, EventModifiers.SHIFT, firstGeneration));
            ui(() -> null); check("Hiding after selection does not append cancel reply", host.replies().size() == 1);
            service.onEvent(model(2, host.generation)); await(() -> showing(presenter));
            MenuItem late = ui(() -> { try { return menu(presenter).getItems().get(0); } catch (Exception error) { throw new IllegalStateException(error); } });
            service.invalidate(2, host.generation); await(() -> !showing(presenter));
            ui(() -> { late.fire(); return null; }); check("Late selection after host invalidation sends no reply", host.replies().size() == 1);
            long cancelGeneration = host.generation; service.onEvent(model(3, cancelGeneration)); await(() -> showing(presenter));
            ui(() -> { try { menu(presenter).hide(); } catch (Exception error) { throw new IllegalStateException(error); } return null; });
            await(() -> host.replies().size() == 2);
            check("Hiding menu sends single cancel reply", reply(host.replies().get(1), 3, -1, 0, cancelGeneration));
            service.setAsyncRequestHandler(request -> CompletableFuture.completedFuture(MenuChoice.select(105))).get(5, TimeUnit.SECONDS);
            long explicitGeneration = host.generation; service.onEvent(model(4, explicitGeneration)); await(() -> host.replies().size() == 3);
            check("Explicit handler takes precedence without displaying default menu", !showing(presenter) && reply(host.replies().get(2), 4, 105, 0, explicitGeneration));
            service.setAsyncRequestHandler(null).get(5, TimeUnit.SECONDS);
            long closeGeneration = host.generation; service.onEvent(model(5, closeGeneration)); await(() -> showing(presenter));
            ui(() -> { presenter.close(); return null; }); await(() -> host.replies().size() == 4); await(() -> !showing(presenter));
            check("Closing registration after restoring default cancels in-flight menu", reply(host.replies().get(3), 5, -1, 0, closeGeneration));
            ui(() -> { presenter.close(); return null; }); check("Repeated close produces no extra replies", host.replies().size() == 4);
            ui(() -> { checkRevoked("Old menu handler immediately cancelled after close", oldHandler); return null; });
            ui(() -> { presenter.attach(); return null; }); presenter.ready().get(5, TimeUnit.SECONDS);
            ui(() -> { checkRevoked("Old menu registration remains cancelled after re-attach", oldHandler); return null; });
            long reopenGeneration = host.generation; service.onEvent(model(6, reopenGeneration)); await(() -> showing(presenter));
            check("Menu displays again after re-registration", menu(presenter) != null);
            ui(() -> { try { menu(presenter).getItems().get(0).fire(); } catch (Exception error) { throw new IllegalStateException(error); } return null; });
            await(() -> host.replies().size() == 5); await(() -> !showing(presenter));
            check("Reopened menu selection belongs strictly to new request", reply(host.replies().get(4), 6, 101, 0, reopenGeneration));
            long queuedGeneration = host.generation;
            ui(() -> { service.onEvent(model(7, queuedGeneration)); presenter.close(); return null; });
            await(() -> host.replies().size() == 6); ui(() -> null);
            check("Close revokes unshown menu and releases controls", !showing(presenter)
                    && ui(() -> presenter.displayedMenus().isEmpty()) && reply(host.replies().get(5), 7, -1, 0, queuedGeneration));
            System.out.println("CHECKS=" + checks + " FAILURES=0");
        } catch (Throwable error) { System.out.println("CHECKS=" + checks + " FAILURES=1"); throw error; }
        finally { ui(() -> { presenter.close(); window.close(); return null; }); service.close(); Platform.exit(); }
    }
}
