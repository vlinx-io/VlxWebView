package io.vlinx.webview.swt;

import io.vlinx.webview.EventModifiers;
import io.vlinx.webview.menu.ContextMenus;
import io.vlinx.webview.menu.MenuChoice;
import io.vlinx.webview.protocol.BodyWriter;
import io.vlinx.webview.protocol.HostChannel;
import io.vlinx.webview.protocol.Message;
import io.vlinx.webview.protocol.MessageType;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.MenuItem;
import org.eclipse.swt.widgets.Shell;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Internal integration test from mock host channel to real SWT popup menu; must run on the first thread on macOS. */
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
    /** Captures the registration already selected by core to test the close race between selection and invocation. */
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
    private static <T> T ui(Display display, Supplier<T> action) throws Exception {
        if (Display.getCurrent() == display) return action.get();
        CompletableFuture<T> value = new CompletableFuture<>();
        display.asyncExec(() -> { try { value.complete(action.get()); } catch (Throwable error) { value.completeExceptionally(error); } });
        return value.get(5, TimeUnit.SECONDS);
    }
    private static void await(BooleanSupplier condition) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < until) Thread.sleep(10);
        if (!condition.getAsBoolean()) throw new AssertionError("Timed out waiting for condition");
    }
    private static Menu menu(Display display, DefaultContextMenuPresenter presenter) throws Exception {
        return ui(display, () -> presenter.displayedMenus().stream()
                .filter(value -> !value.isDisposed() && value.isVisible()).findFirst().orElse(null));
    }
    private static boolean showing(Display display, DefaultContextMenuPresenter presenter) {
        try { return menu(display, presenter) != null; } catch (Exception error) { throw new IllegalStateException(error); }
    }
    private static boolean reply(Message message, long id, int command, int modifiers, long generation) {
        var body = message.reader();
        return body.i64() == id && body.i32() == command && body.i32() == modifiers
                && body.i64() == generation && body.remaining() == 0;
    }
    private static void select(MenuItem item, int modifiers) {
        Event event = new Event(); event.stateMask = modifiers; item.notifyListeners(SWT.Selection, event);
    }
    private static void diagnostics(Host host, List<String> events) {
        System.out.println("MENU_DIAGNOSTIC replyCount=" + host.replies().size() + " generation=" + host.generation);
        for (Message message : host.replies()) {
            var body = message.reader();
            System.out.println("MENU_DIAGNOSTIC reply requestId=" + body.i64() + " commandId=" + body.i32()
                    + " modifiers=" + body.i32() + " generation=" + body.i64());
        }
        for (String event : events) System.out.println("MENU_DIAGNOSTIC " + event);
    }
    public static void main(String[] args) throws Exception {
        Display display = new Display(); Shell window = new Shell(display);
        window.setText("SWT Context Menu Integration"); window.setSize(480, 300);
        var primary = display.getPrimaryMonitor();
        var target = java.util.Arrays.stream(display.getMonitors()).filter(monitor -> !monitor.equals(primary)).findFirst().orElse(primary);
        var bounds = target.getClientArea(); window.setLocation(bounds.x + 60, bounds.y + 60);
        Canvas anchor = new Canvas(window, SWT.NONE); anchor.setBounds(0, 0, 450, 260); window.open();
        Host host = new Host(); ContextMenus service = new ContextMenus(host);
        AtomicReference<io.vlinx.webview.ui.Point> supplied = new AtomicReference<>();
        DefaultContextMenuPresenter presenter = new DefaultContextMenuPresenter(service, anchor, point -> {
            supplied.set(point); return anchor.toDisplay(point.x(), point.y());
        });
        List<String> events = new CopyOnWriteArrayList<>();
        presenter.observe(event -> { if (events.size() < 128) events.add(event); });
        AtomicBoolean done = new AtomicBoolean(); CompletableFuture<Void> result = new CompletableFuture<>();
        Thread worker = new Thread(() -> {
            try {
                ui(display, () -> { presenter.attach(); return null; }); presenter.ready().get(5, TimeUnit.SECONDS);
                check("Default context menu host registration acknowledged", host.generation > 0 && service.isModelProvided());
                var oldHandler = registeredMenu(service);
                long firstGeneration = host.generation;
                CompletableFuture.runAsync(() -> service.onEvent(model(1, firstGeneration))).get(2, TimeUnit.SECONDS);
                check("Callback dispatch returns while menu selection is pending", host.replies().isEmpty());
                await(() -> showing(display, presenter)); Menu first = menu(display, presenter);
                ui(display, () -> {
                    check("Widget coordinates passed to screen conversion", supplied.get().x() == 37 && supplied.get().y() == 51);
                    check("Hidden items omitted and order preserved", first.getItemCount() == 6 && first.getItem(0).getText().equals("&Open_\u6587"));
                    check("Enabled and checked states reflect host model", !first.getItem(5).getEnabled()
                            && first.getItem(1).getSelection() && first.getItem(2).getSelection());
                    check("Submenu and separator preserved", (first.getItem(3).getStyle() & SWT.SEPARATOR) != 0
                            && first.getItem(4).getMenu().getItemCount() == 1);
                    check("Mnemonic preserves literal underscore and Unicode", first.getItem(0).getText().equals("&Open_\u6587"));
                    select(first.getItem(4).getMenu().getItem(0), SWT.SHIFT); return null;
                });
                await(() -> host.replies().size() == 1); await(() -> !showing(display, presenter));
                check("Selection preserves request ID, command ID, modifiers, and target generation", reply(host.replies().get(0), 1, 105, EventModifiers.SHIFT, firstGeneration));
                ui(display, () -> null); check("Hide after selection does not send extra cancel reply", host.replies().size() == 1);
                service.onEvent(model(2, host.generation)); await(() -> showing(display, presenter));
                MenuItem late = ui(display, () -> {
                    try { return menu(display, presenter).getItem(0); } catch (Exception error) { throw new IllegalStateException(error); }
                });
                service.invalidate(2, host.generation); await(() -> !showing(display, presenter));
                ui(display, () -> {
                    check("Menu widget disposed without reply after host invalidation", late.isDisposed() && host.replies().size() == 1); return null;
                });
                long cancelGeneration = host.generation; service.onEvent(model(3, cancelGeneration));
                // On Cocoa, visible includes queued menus; wait until Show fires for the current request before hiding.
                await(() -> showing(display, presenter) && events.stream().anyMatch(event ->
                        event.startsWith("phase=show ") && event.contains(" requestId=3 ")
                                && event.contains(" generation=" + cancelGeneration + " ")));
                ui(display, () -> {
                    System.out.println("MENU_DIAGNOSTIC beforeHide replyCount=" + host.replies().size());
                    try { menu(display, presenter).setVisible(false); } catch (Exception error) { throw new IllegalStateException(error); }
                    System.out.println("MENU_DIAGNOSTIC afterHide replyCount=" + host.replies().size());
                    return null;
                });
                await(() -> host.replies().size() == 2);
                check("Hiding menu sends a single cancel reply for current request", reply(host.replies().get(1), 3, -1, 0, cancelGeneration));
                service.setAsyncRequestHandler(request -> CompletableFuture.completedFuture(MenuChoice.select(105))).get(5, TimeUnit.SECONDS);
                long explicitGeneration = host.generation; service.onEvent(model(4, explicitGeneration)); await(() -> host.replies().size() == 3);
                check("Explicit handler takes precedence without displaying default menu", !showing(display, presenter)
                        && reply(host.replies().get(2), 4, 105, 0, explicitGeneration));
                service.setAsyncRequestHandler(null).get(5, TimeUnit.SECONDS);
                long closeGeneration = host.generation; service.onEvent(model(5, closeGeneration)); await(() -> showing(display, presenter));
                ui(display, () -> { presenter.close(); return null; }); await(() -> host.replies().size() == 4); await(() -> !showing(display, presenter));
                check("Closing registration after restoring default cancels in-flight menu", reply(host.replies().get(3), 5, -1, 0, closeGeneration));
                ui(display, () -> { presenter.close(); return null; }); check("Repeated close does not send extra replies", host.replies().size() == 4);
                ui(display, () -> { checkRevoked("Old menu handler cancels immediately after close", oldHandler); return null; });
                ui(display, () -> { presenter.attach(); return null; }); presenter.ready().get(5, TimeUnit.SECONDS);
                ui(display, () -> { checkRevoked("Old menu handler remains cancelled after re-attach", oldHandler); return null; });
                long reopenGeneration = host.generation; service.onEvent(model(6, reopenGeneration)); await(() -> showing(display, presenter));
                check("Menu displays again after re-registration", menu(display, presenter) != null);
                ui(display, () -> {
                    try { select(menu(display, presenter).getItem(0), 0); } catch (Exception error) { throw new IllegalStateException(error); }
                    return null;
                });
                await(() -> host.replies().size() == 5); await(() -> !showing(display, presenter));
                check("Re-registered menu selection applies only to new request", reply(host.replies().get(4), 6, 101, 0, reopenGeneration));
                long queuedGeneration = host.generation;
                ui(display, () -> { service.onEvent(model(7, queuedGeneration)); presenter.close(); return null; });
                await(() -> host.replies().size() == 6); ui(display, () -> null);
                check("Close cancels queued menu before display and disposes widgets", !showing(display, presenter)
                        && ui(display, () -> presenter.displayedMenus().isEmpty()) && reply(host.replies().get(5), 7, -1, 0, queuedGeneration));
                diagnostics(host, events);
                System.out.println("CHECKS=" + checks + " FAILURES=0"); result.complete(null);
            } catch (Throwable error) {
                diagnostics(host, events);
                System.out.println("CHECKS=" + checks + " FAILURES=1"); result.completeExceptionally(error);
            }
            finally { done.set(true); display.wake(); }
        }, "swt-menu-integration");
        worker.start();
        try {
            while (!done.get()) { if (!display.readAndDispatch()) display.sleep(); }
            result.get(1, TimeUnit.SECONDS);
        } finally {
            presenter.close(); service.close();
            for (Shell shell : display.getShells()) if (!shell.isDisposed()) shell.dispose();
            display.dispose();
        }
    }
}
