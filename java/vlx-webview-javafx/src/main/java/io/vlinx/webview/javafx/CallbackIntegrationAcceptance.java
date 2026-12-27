package io.vlinx.webview.javafx;

import io.vlinx.webview.dialog.JsDialogs;
import io.vlinx.webview.dialog.JsDialogResponse;
import io.vlinx.webview.download.Downloads;
import io.vlinx.webview.protocol.*;
import javafx.application.Platform;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.DialogPane;
import javafx.stage.Window;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.*;

/** CEF-free JavaFX default callback integration acceptance using public widget events and a fake HostChannel. */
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
    /** Captures a previously selected core handler to reproduce revocation between selection and invocation. */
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
                "Late old registration", "", false)).toCompletableFuture();
        try { check(label, result.isCancelled()); }
        finally { result.cancel(false); }
    }
    private static void check(String name, boolean passed) {
        if (!passed) throw new AssertionError(name);
        checks++;
        System.out.println("PASS " + name);
    }
    private static void fx(Runnable action) throws Exception {
        CompletableFuture<Void> done = new CompletableFuture<>();
        Platform.runLater(() -> {
            try { action.run(); done.complete(null); }
            catch (Throwable error) { done.completeExceptionally(error); }
        });
        done.get(5, TimeUnit.SECONDS);
    }
    private static DialogPane pane() {
        for (Window window : Window.getWindows()) {
            if (window.isShowing() && window.getScene().getRoot() instanceof DialogPane found) return found;
        }
        return null;
    }
    private static boolean dialogShowing() {
        var visible = new java.util.concurrent.atomic.AtomicBoolean();
        try { fx(() -> visible.set(pane() != null)); }
        catch (Exception error) { throw new IllegalStateException("Failed to read confirmation dialog state", error); }
        return visible.get();
    }
    private static void await(java.util.function.BooleanSupplier condition) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < until) Thread.sleep(10);
        if (!condition.getAsBoolean()) throw new AssertionError("Timed out waiting for condition");
    }
    private static void checkBitmap() {
        var bitmap = io.vlinx.webview.ui.Bitmap.of(1, 1, new byte[]{0, 0, 64, (byte) 128});
        var image = io.vlinx.webview.javafx.graphics.BitmapImage.toToolkit(bitmap);
        int pixel = image.getPixelReader().getArgb(0, 0);
        check("BGRA premultiplied pixel preserves red channel and alpha",
                (pixel >>> 24) == 128 && Math.abs(((pixel >>> 16) & 255) - 128) <= 1 && (pixel & 0xFFFF) == 0);
        boolean emptyRejected = false;
        try { io.vlinx.webview.javafx.graphics.BitmapImage.toToolkit(io.vlinx.webview.ui.Bitmap.empty()); }
        catch (IllegalArgumentException expected) { emptyRejected = true; }
        check("Empty bitmap conversion is explicitly rejected", emptyRejected);
    }
    public static void main(String[] args) throws Exception {
        CompletableFuture<Void> started = new CompletableFuture<>();
        Platform.startup(() -> { Platform.setImplicitExit(false); started.complete(null); });
        started.get(5, TimeUnit.SECONDS);
        Host host = new Host(); JsDialogs js = new JsDialogs(host); Downloads downloads = new Downloads(host);
        DefaultCallbacks[] callbacks = new DefaultCallbacks[1];
        try {
            fx(() -> { callbacks[0] = new DefaultCallbacks(js, downloads, () -> null); callbacks[0].attach(); });
            callbacks[0].ready().get(5, TimeUnit.SECONDS);
            var oldHandler = registeredDialog(js);
            fx(CallbackIntegrationAcceptance::checkBitmap);
            check("Both default services confirm registration", host.sent.stream().filter(m -> m.type() == MessageType.JS_DIALOG_CONFIG
                    || m.type() == MessageType.DOWNLOAD_CONFIG).count() == 2);
            CompletableFuture.runAsync(() -> js.onEvent(confirmation(1))).get(2, TimeUnit.SECONDS);
            check("Event dispatch returns while reply is pending", host.replies().isEmpty());
            fx(() -> {
                DialogPane pane = pane();
                check("Confirmation dialog is accessible on FX thread", Platform.isFxApplicationThread() && pane != null);
                var accept = pane.getButtonTypes().stream().filter(type ->
                        type.getButtonData() == ButtonBar.ButtonData.OK_DONE).findFirst().orElseThrow();
                ((Button) pane.lookupButton(accept)).fire();
            });
            await(() -> host.replies().size() == 1);
            var first = host.replies().get(0).reader();
            check("User choice is encoded for the matching request", first.i64() == 1 && first.i32() == 0);
            js.setHandlerTimeout(Duration.ofMillis(200)); js.onEvent(confirmation(2));
            await(() -> host.replies().size() == 2);
            fx(() -> check("Confirmation dialog closes after timeout", pane() == null));
            fx(() -> {
                js.onEvent(confirmation(3)); callbacks[0].close();
                checkRevoked("Previously selected old handler is immediately cancelled after close", oldHandler);
            });
            await(() -> host.replies().size() == 3);
            fx(() -> check("Closing registration cancels unshown dialog", pane() == null));
            Thread.sleep(250);
            check("Late UI task does not append duplicate reply", host.replies().size() == 3);
            js.setHandlerTimeout(Duration.ofSeconds(5));
            fx(() -> {
                callbacks[0].attach();
                checkRevoked("Old registration cannot be revived after re-attach", oldHandler);
            });
            callbacks[0].ready().get(5, TimeUnit.SECONDS);
            js.onEvent(confirmation(4));
            await(CallbackIntegrationAcceptance::dialogShowing);
            fx(() -> {
                DialogPane current = pane();
                check("Default confirmation dialog displays after re-registration", current != null);
                var accept = current.getButtonTypes().stream().filter(type ->
                        type.getButtonData() == ButtonBar.ButtonData.OK_DONE).findFirst().orElseThrow();
                ((Button) current.lookupButton(accept)).fire();
            });
            await(() -> host.replies().size() == 4);
            await(() -> !dialogShowing());
            var reopened = host.replies().get(3).reader();
            check("Reopened presentation belongs to new request and replies once", reopened.i64() == 4 && reopened.i32() == 0
                    && host.replies().stream().filter(message -> message.reader().i64() == 4).count() == 1);

            js.setAsyncHandler(request -> CompletableFuture.completedFuture(JsDialogResponse.ok()))
                    .get(5, TimeUnit.SECONDS);
            js.onEvent(confirmation(5));
            await(() -> host.replies().size() == 5);
            var explicit = host.replies().get(4).reader();
            boolean explicitResult = explicit.i64() == 5 && explicit.i32() == 0;
            fx(() -> check("Explicit application handler takes precedence without showing default dialog", explicitResult && pane() == null));

            js.setAsyncHandler(null).get(5, TimeUnit.SECONDS);
            js.onEvent(confirmation(6));
            await(CallbackIntegrationAcceptance::dialogShowing);
            fx(() -> {
                DialogPane current = pane();
                var cancel = current.getButtonTypes().stream().filter(type ->
                        type.getButtonData() == ButtonBar.ButtonData.CANCEL_CLOSE).findFirst().orElseThrow();
                ((Button) current.lookupButton(cancel)).fire();
            });
            await(() -> host.replies().size() == 6);
            await(() -> !dialogShowing());
            var restored = host.replies().get(5).reader();
            check("Clearing explicit handler restores default cancel response", restored.i64() == 6 && restored.i32() == 1
                    && host.replies().stream().filter(message -> message.reader().i64() == 6).count() == 1);
            System.out.println("CHECKS=" + checks + " FAILURES=0");
        } finally {
            fx(() -> { if (callbacks[0] != null) callbacks[0].close(); });
            js.close(); downloads.close(); Platform.exit();
        }
    }
}
