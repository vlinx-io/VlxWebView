package io.vlinx.webview.swing;

import io.vlinx.webview.EventModifiers;
import io.vlinx.webview.menu.ContextMenus;
import io.vlinx.webview.menu.MenuChoice;
import io.vlinx.webview.protocol.BodyWriter;
import io.vlinx.webview.protocol.HostChannel;
import io.vlinx.webview.protocol.Message;
import io.vlinx.webview.protocol.MessageType;
import javax.swing.*;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Internal integration checks from a mock host channel to real Swing popup menus without launching a browser or simulating OS input. */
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
    /** Captures a previously selected core handler registration to cover close races between selection and invocation. */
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
        if (SwingUtilities.isEventDispatchThread()) return action.get();
        AtomicReference<T> value = new AtomicReference<>();
        AtomicReference<Throwable> error = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> { try { value.set(action.get()); } catch (Throwable failure) { error.set(failure); } });
        if (error.get() != null) throw new AssertionError("EDT operation failed", error.get());
        return value.get();
    }
    private static void await(BooleanSupplier condition) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < until) Thread.sleep(10);
        if (!condition.getAsBoolean()) throw new AssertionError("Timed out waiting for condition");
    }
    private static JPopupMenu menu(DefaultContextMenuPresenter presenter) throws Exception {
        return ui(() -> presenter.displayedMenus().stream().filter(JPopupMenu::isVisible).findFirst().orElse(null));
    }
    private static boolean showing(DefaultContextMenuPresenter presenter) {
        try { return menu(presenter) != null; } catch (Exception error) { throw new IllegalStateException(error); }
    }
    private static boolean reply(Message message, long id, int command, int modifiers, long generation) {
        var body = message.reader();
        return body.i64() == id && body.i32() == command && body.i32() == modifiers
                && body.i64() == generation && body.remaining() == 0;
    }
    private static void select(JMenuItem item, int modifiers) {
        ActionEvent event = new ActionEvent(item, ActionEvent.ACTION_PERFORMED, "internal-menu-select", 0, modifiers);
        for (var listener : item.getActionListeners()) listener.actionPerformed(event);
    }
    public static void main(String[] args) throws Exception {
        Host host = new Host(); ContextMenus service = new ContextMenus(host);
        JFrame window = ui(() -> {
            JFrame frame = new JFrame("Swing Context Menu Integration"); frame.setSize(480, 300);
            GraphicsEnvironment environment = GraphicsEnvironment.getLocalGraphicsEnvironment();
            GraphicsDevice primary = environment.getDefaultScreenDevice();
            Rectangle bounds = java.util.Arrays.stream(environment.getScreenDevices()).filter(s -> s != primary)
                    .findFirst().orElse(primary).getDefaultConfiguration().getBounds();
            frame.setLocation(bounds.x + 60, bounds.y + 60); frame.setVisible(true); return frame;
        });
        JPanel anchor = ui(() -> { JPanel panel = new JPanel(); window.setContentPane(panel); window.validate(); return panel; });
        AtomicReference<io.vlinx.webview.ui.Point> supplied = new AtomicReference<>();
        DefaultContextMenuPresenter presenter = new DefaultContextMenuPresenter(service, anchor, point -> {
            supplied.set(point); return new java.awt.Point(point.x(), point.y());
        });
        try {
            ui(() -> { presenter.attach(); return null; }); presenter.ready().get(5, TimeUnit.SECONDS);
            check("Default context menu host registration confirmed", host.generation > 0 && service.isModelProvided());
            var oldHandler = registeredMenu(service);
            long firstGeneration = host.generation;
            CompletableFuture.runAsync(() -> service.onEvent(model(1, firstGeneration))).get(2, TimeUnit.SECONDS);
            check("Event dispatch returns while menu awaits selection", host.replies().isEmpty());
            await(() -> showing(presenter));
            JPopupMenu first = menu(presenter);
            ui(() -> {
                check("Widget coordinates passed to presenter converter", supplied.get().x() == 37 && supplied.get().y() == 51);
                check("Invisible items omitted while preserving order", first.getComponentCount() == 6
                        && ((JMenuItem) first.getComponent(0)).getText().equals("Open_\u6587"));
                check("Disabled and checked states preserved from host model", !first.getComponent(5).isEnabled()
                        && ((JCheckBoxMenuItem) first.getComponent(1)).isSelected()
                        && ((JRadioButtonMenuItem) first.getComponent(2)).isSelected());
                check("Submenu and separator preserved", first.getComponent(3) instanceof JPopupMenu.Separator
                        && ((JMenu) first.getComponent(4)).getItemCount() == 1);
                check("Mnemonic preserves literal underscore and Unicode text", ((JMenuItem) first.getComponent(0)).getMnemonic() == 'O'
                        && ((JMenuItem) first.getComponent(0)).getDisplayedMnemonicIndex() == 0);
                select(((JMenu) first.getComponent(4)).getItem(0), ActionEvent.SHIFT_MASK); return null;
            });
            await(() -> host.replies().size() == 1); await(() -> !showing(presenter));
            check("Selection encodes request ID, command, modifiers, and generation", reply(host.replies().get(0), 1, 105, EventModifiers.SHIFT, firstGeneration));
            ui(() -> null);
            check("Hiding menu after selection appends no cancel reply", host.replies().size() == 1);
            service.onEvent(model(2, host.generation)); await(() -> showing(presenter));
            JPopupMenu revoked = menu(presenter); JMenuItem late = ui(() -> (JMenuItem) revoked.getComponent(0));
            service.invalidate(2, host.generation); await(() -> !showing(presenter));
            ui(() -> { select(late, 0); return null; });
            check("Late selection after host invalidation sends no reply", host.replies().size() == 1);
            long cancelGeneration = host.generation;
            service.onEvent(model(3, cancelGeneration)); await(() -> showing(presenter));
            ui(() -> { try { menu(presenter).setVisible(false); } catch (Exception error) { throw new IllegalStateException(error); } return null; });
            await(() -> host.replies().size() == 2);
            check("Hiding menu sends single cancel reply for active request", reply(host.replies().get(1), 3, -1, 0, cancelGeneration));
            service.setAsyncRequestHandler(request -> CompletableFuture.completedFuture(MenuChoice.select(105))).get(5, TimeUnit.SECONDS);
            long explicitGeneration = host.generation; service.onEvent(model(4, explicitGeneration));
            await(() -> host.replies().size() == 3);
            check("Explicit handler takes precedence without displaying default menu", !showing(presenter)
                    && reply(host.replies().get(2), 4, 105, 0, explicitGeneration));
            service.setAsyncRequestHandler(null).get(5, TimeUnit.SECONDS);
            long closeGeneration = host.generation; service.onEvent(model(5, closeGeneration)); await(() -> showing(presenter));
            ui(() -> { presenter.close(); return null; }); await(() -> host.replies().size() == 4); await(() -> !showing(presenter));
            check("Closing presenter after restoring default cancels in-flight menu", reply(host.replies().get(3), 5, -1, 0, closeGeneration));
            ui(() -> { presenter.close(); return null; });
            check("Repeated close sends no duplicate reply", host.replies().size() == 4);
            ui(() -> { checkRevoked("Captured menu handler cancels immediately after close", oldHandler); return null; });
            ui(() -> { presenter.attach(); return null; }); presenter.ready().get(5, TimeUnit.SECONDS);
            ui(() -> { checkRevoked("Old menu registration stays cancelled after re-attach", oldHandler); return null; });
            long reopenGeneration = host.generation; service.onEvent(model(6, reopenGeneration)); await(() -> showing(presenter));
            check("Menu displays again after re-registration", menu(presenter) != null);
            ui(() -> { try { select((JMenuItem) menu(presenter).getComponent(0), 0); } catch (Exception error) { throw new IllegalStateException(error); } return null; });
            await(() -> host.replies().size() == 5); await(() -> !showing(presenter));
            check("Selection on reopened menu binds solely to new request", reply(host.replies().get(4), 6, 101, 0, reopenGeneration));
            long queuedGeneration = host.generation;
            ui(() -> { service.onEvent(model(7, queuedGeneration)); presenter.close(); return null; });
            await(() -> host.replies().size() == 6); ui(() -> null);
            check("Close revokes queued menu before display and releases popup instances", !showing(presenter)
                    && ui(() -> presenter.displayedMenus().isEmpty()) && reply(host.replies().get(5), 7, -1, 0, queuedGeneration));
            System.out.println("CHECKS=" + checks + " FAILURES=0");
        } catch (Throwable error) {
            System.out.println("CHECKS=" + checks + " FAILURES=1"); throw error;
        } finally {
            ui(() -> { presenter.close(); window.dispose(); return null; }); service.close();
        }
    }
}
