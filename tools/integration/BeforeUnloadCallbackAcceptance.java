import io.vlinx.webview.callback.HandlerRegistration;
import io.vlinx.webview.dialog.*;
import io.vlinx.webview.protocol.*;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

/** Browserless verification of beforeunload exceptions, cancellation, and request lifecycle replies. */
public final class BeforeUnloadCallbackAcceptance {
    private static int checks;
    private static final class Host implements HostChannel {
        final List<Message> sent = new CopyOnWriteArrayList<>();
        public CompletableFuture<Message> send(int type, byte[] body) {
            sent.add(new Message(type, 1, body));
            return CompletableFuture.completedFuture(new Message(MessageType.OK, 1, new byte[0]));
        }
        List<Message> replies() { return sent.stream().filter(m -> m.type() == MessageType.JS_DIALOG_RESULT).toList(); }
    }
    private static Message event(long id, JsDialogType type) {
        return Message.event(MessageType.JS_DIALOG, new BodyWriter().i64(id).i32(switch (type) { case ALERT -> 0; case CONFIRM -> 1; case PROMPT -> 2; case BEFORE_UNLOAD -> 3; })
                .string("https://synthetic.invalid").string("Synthetic dialog").string("").u8(0).toBytes());
    }
    private static void check(String label, boolean ok) {
        if (!ok) throw new AssertionError(label);
        checks++;
        System.out.println("PASS " + label);
    }
    private static void until(BooleanSupplier predicate) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (System.nanoTime() < deadline) {
            if (predicate.getAsBoolean()) return;
            Thread.sleep(5);
        }
        throw new AssertionError("Timed out waiting for reply");
    }
    private static int code(Host host, int index, long id) {
        var r = host.replies().get(index).reader();
        if (r.i64() != id) throw new AssertionError("Reply request identity mismatch");
        int code = r.i32(); r.string();
        if (r.remaining() != 0) throw new AssertionError("Unexpected reply fields");
        return code;
    }
    public static void main(String[] args) throws Exception {
        Host host = new Host(); JsDialogs dialogs = new JsDialogs(host);
        try {
            dialogs.setHandler(q -> { throw new IllegalStateException("Synthetic handler failure"); }).join();
            dialogs.onEvent(event(1, JsDialogType.BEFORE_UNLOAD));
            check("beforeunload synchronous exception leaves", code(host, 0, 1) == JsDialogResponse.leave().code());
            dialogs.onEvent(event(2, JsDialogType.CONFIRM));
            check("confirm exception still cancels", code(host, 1, 2) == JsDialogResponse.cancel().code());
            dialogs.onEvent(event(3, JsDialogType.PROMPT));
            check("prompt exception still cancels", code(host, 2, 3) == JsDialogResponse.cancel().code());
            dialogs.setAsyncHandler(q -> CompletableFuture.failedFuture(new IllegalStateException("Synthetic async failure"))).join();
            dialogs.onEvent(event(4, JsDialogType.BEFORE_UNLOAD));
            check("beforeunload async exception leaves", code(host, 3, 4) == JsDialogResponse.leave().code());
            dialogs.setAsyncHandler(q -> CompletableFuture.failedFuture(new CompletionException(new CancellationException()))).join();
            dialogs.onEvent(event(5, JsDialogType.BEFORE_UNLOAD));
            check("wrapped cancellation keeps page", code(host, 4, 5) == JsDialogResponse.cancel().code());
            CompletableFuture<JsDialogResponse> canceled = new CompletableFuture<>(); canceled.cancel(false);
            dialogs.setAsyncHandler(q -> canceled).join(); dialogs.onEvent(event(6, JsDialogType.BEFORE_UNLOAD));
            check("canceled UI future keeps page", code(host, 5, 6) == JsDialogResponse.cancel().code());
            dialogs.setHandler(q -> JsDialogResponse.cancel()).join(); dialogs.onEvent(event(7, JsDialogType.BEFORE_UNLOAD));
            check("explicit stay keeps page", code(host, 6, 7) == JsDialogResponse.cancel().code());
            dialogs.setAsyncHandler(q -> null).join(); dialogs.onEvent(event(8, JsDialogType.BEFORE_UNLOAD));
            check("null stage keeps page", code(host, 7, 8) == JsDialogResponse.cancel().code());
            dialogs.setAsyncHandler(q -> CompletableFuture.completedFuture(null)).join(); dialogs.onEvent(event(9, JsDialogType.BEFORE_UNLOAD));
            check("null answer keeps page", code(host, 8, 9) == JsDialogResponse.cancel().code());
            CompletableFuture<JsDialogResponse> timed = new CompletableFuture<>();
            dialogs.setHandlerTimeout(Duration.ofMillis(30)); dialogs.setAsyncHandler(q -> timed).join();
            dialogs.onEvent(event(10, JsDialogType.BEFORE_UNLOAD)); until(() -> host.replies().size() == 10);
            check("timeout cancels once and keeps page", timed.isCancelled() && code(host, 9, 10) == JsDialogResponse.cancel().code());
            dialogs.setHandlerTimeout(Duration.ofSeconds(2)); dialogs.setAsyncHandler(null).join();
            CompletableFuture<JsDialogResponse> revoked = new CompletableFuture<>();
            HandlerRegistration registration = dialogs.registerDefaultHandler(new Object(), q -> revoked);
            registration.ready().join(); dialogs.onEvent(event(11, JsDialogType.BEFORE_UNLOAD)); registration.close();
            check("owner revoke cancels UI and keeps page", revoked.isCancelled() && code(host, 10, 11) == JsDialogResponse.cancel().code());
            CompletableFuture<JsDialogResponse> invalid = new CompletableFuture<>();
            dialogs.setAsyncHandler(q -> invalid).join(); dialogs.onEvent(event(12, JsDialogType.BEFORE_UNLOAD)); dialogs.invalidateRequest(12);
            check("host invalidation sends no expired reply", invalid.isCancelled() && host.replies().size() == 11);
            dialogs.setHandler(q -> JsDialogResponse.leave()).join(); dialogs.onEvent(event(13, JsDialogType.BEFORE_UNLOAD)); dialogs.onEvent(event(13, JsDialogType.BEFORE_UNLOAD));
            check("explicit leave and duplicate request reply once", host.replies().size() == 12 && code(host, 11, 13) == JsDialogResponse.leave().code());
            CompletableFuture<JsDialogResponse> replaced = new CompletableFuture<>();
            dialogs.setAsyncHandler(q -> replaced).join(); dialogs.onEvent(event(14, JsDialogType.BEFORE_UNLOAD));
            dialogs.setHandler(q -> JsDialogResponse.leave()).join();
            check("handler replacement keeps pending page", replaced.isCancelled() && code(host, 12, 14) == JsDialogResponse.cancel().code());
            CompletableFuture<JsDialogResponse> closed = new CompletableFuture<>();
            dialogs.setAsyncHandler(q -> closed).join(); dialogs.onEvent(event(15, JsDialogType.BEFORE_UNLOAD)); dialogs.close();
            check("service close cancels without late reply", closed.isCancelled() && host.replies().size() == 13);
        } finally { dialogs.close(); }
        Host syncHost = new Host();
        try (JsDialogs syncDialogs = new JsDialogs(syncHost)) {
            syncDialogs.setHandler(q -> { throw new CancellationException("Synthetic synchronous failure"); }).join();
            syncDialogs.onEvent(event(1, JsDialogType.BEFORE_UNLOAD));
            check("beforeunload synchronous cancellation exception leaves", code(syncHost, 0, 1) == JsDialogResponse.leave().code());
            syncDialogs.setHandler(q -> { throw new CompletionException(new CancellationException("Synthetic wrapped synchronous failure")); }).join();
            syncDialogs.onEvent(event(2, JsDialogType.BEFORE_UNLOAD));
            check("beforeunload wrapped synchronous cancellation exception leaves", code(syncHost, 1, 2) == JsDialogResponse.leave().code());
        }
        System.out.println("CHECKS " + checks + " FAILURES 0");
    }
}
