package io.vlinx.webview.swt;

import io.vlinx.webview.dialog.JsDialogs;
import io.vlinx.webview.dialog.JsDialogResponse;
import io.vlinx.webview.download.Downloads;
import io.vlinx.webview.protocol.*;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.*;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Headless-CEF SWT default callback integration acceptance test; must run on the first thread on macOS. */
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
    /** Captures the previous handler already selected by core to reproduce revocation between selection and invocation. */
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
                "Late invocation on revoked registration", "", false)).toCompletableFuture();
        try { check(label, result.isCancelled()); }
        finally { result.cancel(false); }
    }
    private static void check(String name, boolean passed) {
        if (!passed) throw new AssertionError(name);
        checks++;
        System.out.println("PASS " + name);
    }
    private static void ui(Display display, Runnable action) throws Exception {
        CompletableFuture<Void> done = new CompletableFuture<>();
        display.asyncExec(() -> {
            try { action.run(); done.complete(null); }
            catch (Throwable error) { done.completeExceptionally(error); }
        });
        done.get(5, TimeUnit.SECONDS);
    }
    private static Shell dialog(Display display, Shell owner) {
        for (Shell window : display.getShells()) if (window != owner && !window.isDisposed() && window.isVisible()) return window;
        return null;
    }
    private static boolean dialogShowing(Display display, Shell owner) {
        AtomicBoolean visible = new AtomicBoolean();
        try { ui(display, () -> visible.set(dialog(display, owner) != null)); }
        catch (Exception error) { throw new IllegalStateException("Failed to query confirmation dialog state", error); }
        return visible.get();
    }
    private static void await(java.util.function.BooleanSupplier condition) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < until) Thread.sleep(10);
        if (!condition.getAsBoolean()) throw new AssertionError("Timed out waiting for condition");
    }
    private static void checkBitmap(Display display) {
        var bitmap = io.vlinx.webview.ui.Bitmap.of(1, 1, new byte[]{0, 0, 64, (byte) 128});
        var image = io.vlinx.webview.swt.graphics.BitmapImage.toToolkit(display, bitmap);
        org.eclipse.swt.graphics.RGB color;
        int alpha;
        try {
            var data = image.getImageData();
            color = data.palette.getRGB(data.getPixel(0, 0));
            alpha = data.getAlpha(0, 0);
        } finally { image.dispose(); }
        check("Premultiplied BGRA pixel preserves red channel and alpha",
                alpha == 128 && Math.abs(color.red - 128) <= 1 && color.green == 0 && color.blue == 0);
        boolean emptyRejected = false;
        try { io.vlinx.webview.swt.graphics.BitmapImage.toToolkit(display, io.vlinx.webview.ui.Bitmap.empty()); }
        catch (IllegalArgumentException expected) { emptyRejected = true; }
        check("Empty bitmap is explicitly rejected", emptyRejected);
        byte[] frame = {0, 0, 64, (byte) 128, 20, 40, 60, (byte) 255, 0, 0, 0, 0};
        var frameData = new org.eclipse.swt.graphics.ImageData(3, 1, 32,
                new org.eclipse.swt.graphics.PaletteData(0x0000FF00, 0x00FF0000, 0xFF000000), 4, frame);
        FramePixels.restoreStraightAlpha(frameData, frame);
        var frameImage = new org.eclipse.swt.graphics.Image(display, frameData);
        try {
            var actual = frameImage.getImageData();
            var translucent = actual.palette.getRGB(actual.getPixel(0, 0));
            var opaque = actual.palette.getRGB(actual.getPixel(1, 0));
            check("Shared frame translucent premultiplied color restored in SWT",
                    actual.getAlpha(0, 0) == 128 && translucent.red == 128
                            && translucent.green == 0 && translucent.blue == 0);
            check("Shared frame opaque color and transparent pixel preserved",
                    actual.getAlpha(1, 0) == 255 && opaque.red == 60 && opaque.green == 40
                            && opaque.blue == 20 && actual.getAlpha(2, 0) == 0);
        } finally { frameImage.dispose(); }
    }
    private static void checkFunctionKeys() {
        for (int index = 0; index < 19; index++) {
            int converted = SwtKeys.toSwingKeyCode(SWT.F1 + index);
            var translated = io.vlinx.webview.KeyTranslation.ofKeyCode(converted, SwtKeys.CHAR_UNDEFINED);
            check("SWT F" + (index + 1) + " forwards CEF function key and non-zero character",
                    translated.windowsKeyCode() == 0x70 + index && translated.character() != 0);
        }
    }
    public static void main(String[] args) throws Exception {
        Display display = new Display();
        Shell owner = new Shell(display);
        Host host = new Host(); JsDialogs js = new JsDialogs(host); Downloads downloads = new Downloads(host);
        DefaultCallbacks[] callbacks = { new DefaultCallbacks(js, downloads, display, () -> owner) };
        AtomicBoolean done = new AtomicBoolean();
        CompletableFuture<Void> result = new CompletableFuture<>();
        Thread worker = new Thread(() -> {
            try {
                checkFunctionKeys();
                callbacks[0].ready().get(5, TimeUnit.SECONDS);
                var oldHandler = registeredDialog(js);
                ui(display, () -> checkBitmap(display));
                check("Both default services acknowledged registration", host.sent.stream().filter(m -> m.type() == MessageType.JS_DIALOG_CONFIG
                        || m.type() == MessageType.DOWNLOAD_CONFIG).count() == 2);
                js.onEvent(confirmation(1));
                check("Event dispatch returns while reply is pending", host.replies().isEmpty());
                ui(display, () -> {
                    Shell window = dialog(display, owner);
                    check("Confirmation dialog is accessible on Display thread", Display.getCurrent() == display && window != null);
                    for (Control control : window.getChildren()) if (control instanceof Button button && button.getText().equals("OK")) {
                        button.notifyListeners(SWT.Selection, new Event()); break;
                    }
                });
                await(() -> host.replies().size() == 1);
                var first = host.replies().get(0).reader();
                check("User selection encoded for matching request", first.i64() == 1 && first.i32() == 0);
                js.setHandlerTimeout(Duration.ofMillis(200)); js.onEvent(confirmation(2));
                await(() -> host.replies().size() == 2);
                ui(display, () -> check("Confirmation dialog closed after timeout", dialog(display, owner) == null));
                ui(display, () -> {
                    js.onEvent(confirmation(3)); callbacks[0].close();
                    checkRevoked("Previously selected handler cancels immediately after close", oldHandler);
                });
                await(() -> host.replies().size() == 3);
                ui(display, () -> check("Closing registration cancels dialog before display", dialog(display, owner) == null));
                Thread.sleep(250);
                check("Late UI task does not send duplicate reply", host.replies().size() == 3);
                js.setHandlerTimeout(Duration.ofSeconds(5));
                ui(display, () -> {
                    callbacks[0] = new DefaultCallbacks(js, downloads, display, () -> owner);
                    checkRevoked("Old handler remains cancelled after new presenter registers", oldHandler);
                });
                callbacks[0].ready().get(5, TimeUnit.SECONDS);
                js.onEvent(confirmation(4));
                await(() -> dialogShowing(display, owner));
                ui(display, () -> {
                    Shell current = dialog(display, owner);
                    check("Default confirmation dialog displays after re-registration", current != null);
                    for (Control control : current.getChildren()) {
                        if (control instanceof Button button && button.getText().equals("OK")) {
                            button.notifyListeners(SWT.Selection, new Event());
                            break;
                        }
                    }
                });
                await(() -> host.replies().size() == 4);
                await(() -> !dialogShowing(display, owner));
                var reopened = host.replies().get(3).reader();
                check("Re-registered dialog matches new request and replies once", reopened.i64() == 4 && reopened.i32() == 0
                        && host.replies().stream().filter(message -> message.reader().i64() == 4).count() == 1);

                js.setAsyncHandler(request -> CompletableFuture.completedFuture(JsDialogResponse.ok()))
                        .get(5, TimeUnit.SECONDS);
                js.onEvent(confirmation(5));
                await(() -> host.replies().size() == 5);
                var explicit = host.replies().get(4).reader();
                boolean explicitResult = explicit.i64() == 5 && explicit.i32() == 0;
                ui(display, () -> check("Explicit application handler takes precedence without showing default dialog",
                        explicitResult && dialog(display, owner) == null));

                js.setAsyncHandler(null).get(5, TimeUnit.SECONDS);
                js.onEvent(confirmation(6));
                await(() -> dialogShowing(display, owner));
                ui(display, () -> {
                    Shell current = dialog(display, owner);
                    for (Control control : current.getChildren()) {
                        if (control instanceof Button button && button.getText().equals("Cancel")) {
                            button.notifyListeners(SWT.Selection, new Event());
                            break;
                        }
                    }
                });
                await(() -> host.replies().size() == 6);
                await(() -> !dialogShowing(display, owner));
                var restored = host.replies().get(5).reader();
                check("Clearing explicit handler restores default cancel behavior", restored.i64() == 6 && restored.i32() == 1
                        && host.replies().stream().filter(message -> message.reader().i64() == 6).count() == 1);
                System.out.println("CHECKS=" + checks + " FAILURES=0");
                result.complete(null);
            } catch (Throwable error) { result.completeExceptionally(error); }
            finally { done.set(true); display.wake(); }
        }, "swt-callback-integration");
        worker.start();
        try {
            while (!done.get()) { if (!display.readAndDispatch()) display.sleep(); }
            result.get(1, TimeUnit.SECONDS);
        } finally {
            callbacks[0].close(); js.close(); downloads.close();
            for (Shell window : display.getShells()) if (!window.isDisposed()) window.dispose();
            display.dispose();
        }
    }
}
