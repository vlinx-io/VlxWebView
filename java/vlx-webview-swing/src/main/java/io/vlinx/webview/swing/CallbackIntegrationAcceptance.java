package io.vlinx.webview.swing;

import io.vlinx.webview.dialog.JsDialogs;
import io.vlinx.webview.dialog.JsDialogResponse;
import io.vlinx.webview.download.Downloads;
import io.vlinx.webview.protocol.*;
import javax.swing.*;
import java.awt.*;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.*;

/** CEF-free Swing default callback integration acceptance; synthetic JOptionPane selection does not substitute for live browser UI verification. */
public final class CallbackIntegrationAcceptance {
    private static int checks;
    private static final class Host implements HostChannel {
        final List<Message> sent = new CopyOnWriteArrayList<>();
        public CompletableFuture<Message> send(int type, byte[] body) {
            sent.add(new Message(type, 1, body));
            return CompletableFuture.completedFuture(new Message(MessageType.OK, 1, new byte[0]));
        }
        List<Message> replies() { return sent.stream().filter(m -> m.type() == MessageType.JS_DIALOG_RESULT).toList(); }
    }
    private static Message confirmation(long id) {
        return Message.event(MessageType.JS_DIALOG, new BodyWriter().i64(id).i32(1)
                .string("https://example.invalid").string("Internal callback acceptance").string("").u8(0).toBytes());
    }
    /** Captures a previously selected handler reference to exercise the race window where registration is revoked before invocation. */
    @SuppressWarnings("unchecked")
    private static java.util.function.Function<io.vlinx.webview.dialog.JsDialogRequest,
            java.util.concurrent.CompletionStage<JsDialogResponse>> registeredDialog(JsDialogs js) throws Exception {
        var handlersField = JsDialogs.class.getDeclaredField("handlers");
        handlersField.setAccessible(true);
        Object handlers = handlersField.get(js);
        var defaultsField = handlers.getClass().getDeclaredField("defaults");
        defaultsField.setAccessible(true);
        Object entry = ((List<?>) defaultsField.get(handlers)).get(0);
        var handlerField = entry.getClass().getDeclaredField("handler");
        handlerField.setAccessible(true);
        return (java.util.function.Function<io.vlinx.webview.dialog.JsDialogRequest,
                java.util.concurrent.CompletionStage<JsDialogResponse>>) handlerField.get(entry);
    }
    private static void checkRevoked(String label, java.util.function.Function<
            io.vlinx.webview.dialog.JsDialogRequest, java.util.concurrent.CompletionStage<JsDialogResponse>> handler) {
        var result = handler.apply(new io.vlinx.webview.dialog.JsDialogRequest(99,
                io.vlinx.webview.dialog.JsDialogType.CONFIRM, "https://example.invalid",
                "Late call on revoked registration", "", false)).toCompletableFuture();
        try { check(label, result.isCancelled()); }
        finally { result.cancel(false); }
    }
    private static void check(String name, boolean passed) {
        if (!passed) throw new AssertionError(name);
        checks++;
        System.out.println("PASS " + name);
    }
    private static void await(java.util.function.BooleanSupplier condition) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < until) Thread.sleep(10);
        if (!condition.getAsBoolean()) throw new AssertionError("Timed out waiting for condition");
    }
    private static JOptionPane pane(Component component) {
        if (component instanceof JOptionPane found) return found;
        if (component instanceof Container parent) for (Component child : parent.getComponents()) {
            JOptionPane found = pane(child);
            if (found != null) return found;
        }
        return null;
    }
    private static JDialog dialog() {
        for (Window window : Window.getWindows()) {
            if (window instanceof JDialog found && found.isShowing() && pane(found) != null) return found;
        }
        return null;
    }
    private static boolean dialogShowing() {
        java.util.concurrent.atomic.AtomicBoolean showing = new java.util.concurrent.atomic.AtomicBoolean();
        try { SwingUtilities.invokeAndWait(() -> showing.set(dialog() != null)); }
        catch (Exception error) { throw new IllegalStateException("Failed to read dialog state", error); }
        return showing.get();
    }
    private static void checkBitmap() {
        var bitmap = io.vlinx.webview.ui.Bitmap.of(1, 1, new byte[]{0, 0, 64, (byte) 128});
        var image = io.vlinx.webview.swing.graphics.BitmapImage.toToolkit(bitmap);
        int pixel = image.getRGB(0, 0);
        check("BGRA premultiplied pixel preserves red channel and alpha",
                (pixel >>> 24) == 128 && Math.abs(((pixel >>> 16) & 255) - 128) <= 1 && (pixel & 0xFFFF) == 0);
        boolean emptyRejected = false;
        try { io.vlinx.webview.swing.graphics.BitmapImage.toToolkit(io.vlinx.webview.ui.Bitmap.empty()); }
        catch (IllegalArgumentException expected) { emptyRejected = true; }
        check("Empty bitmap explicitly rejects conversion", emptyRejected);
    }
    public static void main(String[] args) throws Exception {
        Host host = new Host();
        JsDialogs js = new JsDialogs(host);
        Downloads downloads = new Downloads(host);
        DefaultCallbacks[] callbacks = new DefaultCallbacks[1];
        try {
            SwingUtilities.invokeAndWait(() -> {
                callbacks[0] = new DefaultCallbacks(js, downloads, new JPanel());
                callbacks[0].attach();
            });
            callbacks[0].ready().get(5, TimeUnit.SECONDS);
            var oldHandler = registeredDialog(js);
            SwingUtilities.invokeAndWait(CallbackIntegrationAcceptance::checkBitmap);
            check("Both default services confirm host registration", host.sent.stream().filter(m -> m.type() == MessageType.JS_DIALOG_CONFIG
                    || m.type() == MessageType.DOWNLOAD_CONFIG).count() == 2);
            CompletableFuture.runAsync(() -> js.onEvent(confirmation(1))).get(2, TimeUnit.SECONDS);
            check("Event dispatch returns while awaiting user response", host.replies().isEmpty());
            await(CallbackIntegrationAcceptance::dialogShowing);
            SwingUtilities.invokeAndWait(() -> {
                check("Confirmation dialog is accessible on EDT", SwingUtilities.isEventDispatchThread() && dialog() != null);
                pane(dialog()).setValue("OK");
            });
            await(() -> host.replies().size() == 1);
            var first = host.replies().get(0).reader();
            check("User choice encoded for matching request ID", first.i64() == 1 && first.i32() == 0);
            js.setHandlerTimeout(Duration.ofMillis(200));
            js.onEvent(confirmation(2));
            await(() -> host.replies().size() == 2);
            await(() -> !dialogShowing());
            var timeout = host.replies().get(1).reader();
            check("Timeout replies with cancel once and disposes dialog", timeout.i64() == 2 && timeout.i32() == 1);
            SwingUtilities.invokeAndWait(() -> {
                js.onEvent(confirmation(3));
                callbacks[0].close();
                checkRevoked("Previously captured handler cancels immediately after close", oldHandler);
            });
            await(() -> host.replies().size() == 3);
            SwingUtilities.invokeAndWait(() -> check("Closing registration cancels pending dialog before display", dialog() == null));
            Thread.sleep(250);
            check("Late UI task appends no duplicate reply", host.replies().size() == 3);
            js.setHandlerTimeout(Duration.ofSeconds(5));
            SwingUtilities.invokeAndWait(() -> {
                callbacks[0].attach();
                checkRevoked("Old registration remains revoked after re-attach", oldHandler);
            });
            callbacks[0].ready().get(5, TimeUnit.SECONDS);
            js.onEvent(confirmation(4));
            await(CallbackIntegrationAcceptance::dialogShowing);
            SwingUtilities.invokeAndWait(() -> {
                check("Default confirmation dialog displays after re-registration", dialog() != null);
                pane(dialog()).setValue("OK");
            });
            await(() -> host.replies().size() == 4);
            await(() -> !dialogShowing());
            var reopened = host.replies().get(3).reader();
            check("Reopened dialog replies to new request exactly once", reopened.i64() == 4 && reopened.i32() == 0
                    && host.replies().stream().filter(message -> message.reader().i64() == 4).count() == 1);

            js.setAsyncHandler(request -> CompletableFuture.completedFuture(JsDialogResponse.ok()))
                    .get(5, TimeUnit.SECONDS);
            js.onEvent(confirmation(5));
            await(() -> host.replies().size() == 5);
            var explicit = host.replies().get(4).reader();
            boolean explicitResult = explicit.i64() == 5 && explicit.i32() == 0;
            SwingUtilities.invokeAndWait(() -> check("Explicit application handler takes precedence without showing default dialog",
                    explicitResult && dialog() == null));

            js.setAsyncHandler(null).get(5, TimeUnit.SECONDS);
            js.onEvent(confirmation(6));
            await(CallbackIntegrationAcceptance::dialogShowing);
            SwingUtilities.invokeAndWait(() -> pane(dialog()).setValue("Cancel"));
            await(() -> host.replies().size() == 6);
            await(() -> !dialogShowing());
            var restored = host.replies().get(5).reader();
            check("Clearing explicit handler restores default cancel handling", restored.i64() == 6 && restored.i32() == 1
                    && host.replies().stream().filter(message -> message.reader().i64() == 6).count() == 1);
            System.out.println("CHECKS=" + checks + " FAILURES=0");
        } finally {
            SwingUtilities.invokeAndWait(() -> { if (callbacks[0] != null) callbacks[0].close(); });
            js.close(); downloads.close();
        }
    }
}
