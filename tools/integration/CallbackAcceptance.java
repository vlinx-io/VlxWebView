package io.vlinx.webview.integration;

import io.vlinx.webview.callback.HandlerRegistration;
import io.vlinx.webview.dialog.*;
import io.vlinx.webview.download.*;
import io.vlinx.webview.net.*;
import io.vlinx.webview.permission.*;
import io.vlinx.webview.protocol.*;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;

/** Browserless core callback acceptance test: verifies reply encoding, precedence, cancellation, and non-blocking events. */
public final class CallbackAcceptance {
    private static int checks;
    private static final class Host implements HostChannel {
        final List<Message> sent = new CopyOnWriteArrayList<>();
        @Override public CompletableFuture<Message> send(int type, byte[] body) {
            sent.add(new Message(type, 1, body));
            return CompletableFuture.completedFuture(new Message(MessageType.OK, 1, new byte[0]));
        }
        List<Message> replies(int type) { return sent.stream().filter(m -> m.type() == type).toList(); }
    }
    private static Message dialog(long id) {
        return Message.event(MessageType.JS_DIALOG, new BodyWriter().i64(id).i32(1)
                .string("https://example.invalid").string("Synthetic confirmation")
                .string("").u8(0).toBytes());
    }
    private static void check(String scenario, boolean result) {
        if (!result) throw new AssertionError(scenario);
        checks++;
        System.out.println("PASS " + scenario);
    }
    private static long id(Message message) { return message.reader().i64(); }
    private static int code(Message message) { var r = message.reader(); r.i64(); return r.i32(); }

    public static void main(String[] args) throws Exception {
        Host host = new Host();
        JsDialogs dialogs = new JsDialogs(host);
        CompletableFuture<JsDialogResponse> first = new CompletableFuture<>();
        CompletableFuture<JsDialogResponse> second = new CompletableFuture<>();
        dialogs.setAsyncHandler(q -> q.id() == 1 ? first : second).join();
        dialogs.onEvent(dialog(1));
        dialogs.onEvent(dialog(2));
        check("still receives next event while awaiting reply", host.replies(MessageType.JS_DIALOG_RESULT).isEmpty());
        dialogs.onEvent(dialog(1));
        second.complete(JsDialogResponse.ok("second"));
        first.complete(JsDialogResponse.cancel());
        List<Message> replies = host.replies(MessageType.JS_DIALOG_RESULT);
        check("out-of-order completions preserve request IDs", replies.size() == 2 && id(replies.get(0)) == 2 && id(replies.get(1)) == 1);
        check("duplicate pending request replies only once", replies.size() == 2);
        dialogs.onEvent(dialog(1));
        check("duplicate completed request does not reply again", host.replies(MessageType.JS_DIALOG_RESULT).size() == 2);

        Host defaultsHost = new Host();
        JsDialogs defaults = new JsDialogs(defaultsHost);
        HandlerRegistration older = defaults.registerDefaultHandler(new Object(), q ->
                CompletableFuture.completedFuture(JsDialogResponse.cancel()));
        HandlerRegistration newer = defaults.registerDefaultHandler(new Object(), q ->
                CompletableFuture.completedFuture(JsDialogResponse.ok()));
        older.ready().join(); newer.ready().join();
        defaults.setHandler(q -> JsDialogResponse.cancel()).join();
        defaults.onEvent(dialog(3));
        check("explicit handler takes precedence over UI default", code(defaultsHost.replies(MessageType.JS_DIALOG_RESULT).get(0)) == JsDialogResponse.cancel().code());
        defaults.setHandler(null).join();
        defaults.onEvent(dialog(4));
        check("clearing explicit handler restores latest default", code(defaultsHost.replies(MessageType.JS_DIALOG_RESULT).get(1)) == JsDialogResponse.ok().code());
        newer.close(); defaults.onEvent(dialog(5));
        check("closing default registration restores previous owner", code(defaultsHost.replies(MessageType.JS_DIALOG_RESULT).get(2)) == JsDialogResponse.cancel().code());

        Host lifecycleHost = new Host();
        JsDialogs lifecycle = new JsDialogs(lifecycleHost);
        CompletableFuture<JsDialogResponse> replaced = new CompletableFuture<>();
        lifecycle.setAsyncHandler(q -> replaced).join();
        lifecycle.onEvent(dialog(6));
        lifecycle.setHandler(q -> JsDialogResponse.ok()).join();
        check("replacing handler cancels old stage and replies cancel", replaced.isCancelled() && lifecycleHost.replies(MessageType.JS_DIALOG_RESULT).size() == 1
                && code(lifecycleHost.replies(MessageType.JS_DIALOG_RESULT).get(0)) == JsDialogResponse.cancel().code());
        replaced.complete(JsDialogResponse.ok());
        check("late completion does not send duplicate reply", lifecycleHost.replies(MessageType.JS_DIALOG_RESULT).size() == 1);

        lifecycle.setAsyncHandler(q -> null).join(); lifecycle.onEvent(dialog(7));
        check("null stage replies cancel", code(lifecycleHost.replies(MessageType.JS_DIALOG_RESULT).get(1)) == JsDialogResponse.cancel().code());
        lifecycle.setAsyncHandler(q -> { throw new IllegalStateException("Synthetic failure"); }).join();
        lifecycle.onEvent(dialog(8));
        check("handler exception replies cancel", code(lifecycleHost.replies(MessageType.JS_DIALOG_RESULT).get(2)) == JsDialogResponse.cancel().code());
        lifecycle.setAsyncHandler(q -> CompletableFuture.failedFuture(new IllegalStateException("Synthetic async failure"))).join();
        lifecycle.onEvent(dialog(9));
        check("async rejection replies cancel", code(lifecycleHost.replies(MessageType.JS_DIALOG_RESULT).get(3)) == JsDialogResponse.cancel().code());

        CompletableFuture<JsDialogResponse> timed = new CompletableFuture<>();
        lifecycle.setHandlerTimeout(Duration.ofMillis(20)); lifecycle.setAsyncHandler(q -> timed).join();
        lifecycle.onEvent(dialog(10));
        long deadline = System.nanoTime() + Duration.ofSeconds(2).toNanos();
        while (!timed.isCancelled() && System.nanoTime() < deadline) Thread.sleep(5);
        check("timeout cancels stage and replies once", timed.isCancelled() && lifecycleHost.replies(MessageType.JS_DIALOG_RESULT).size() == 5);

        CompletableFuture<JsDialogResponse> invalid = new CompletableFuture<>();
        lifecycle.setHandlerTimeout(Duration.ofSeconds(5)); lifecycle.setAsyncHandler(q -> invalid).join();
        lifecycle.onEvent(dialog(11)); lifecycle.invalidateRequest(11);
        check("host invalidation cancels UI and does not reply to expired request", invalid.isCancelled() && lifecycleHost.replies(MessageType.JS_DIALOG_RESULT).size() == 5);
        CompletableFuture<JsDialogResponse> closed = new CompletableFuture<>();
        lifecycle.setAsyncHandler(q -> closed).join(); lifecycle.onEvent(dialog(12)); lifecycle.close();
        check("close cancels stage and stops sending replies", closed.isCancelled() && lifecycleHost.replies(MessageType.JS_DIALOG_RESULT).size() == 5);

        Host permissionHost = new Host();
        Permissions permissions = new Permissions(permissionHost);
        CompletableFuture<PermissionResponse> permission = new CompletableFuture<>();
        permissions.setAsyncHandler(q -> permission).join();
        permissions.onEvent(Message.event(MessageType.PERMISSION_REQUEST,
                new BodyWriter().i64(13).u8(1).string("https://example.invalid").i32(1).string("").toBytes()));
        check("pending permission does not reply prematurely", permissionHost.replies(MessageType.PERMISSION_RESULT).isEmpty());
        permission.complete(PermissionResponse.deny());
        check("permission result preserves original ID", id(permissionHost.replies(MessageType.PERMISSION_RESULT).get(0)) == 13);

        Host downloadHost = new Host();
        Downloads downloads = new Downloads(downloadHost);
        CompletableFuture<DownloadDecision> download = new CompletableFuture<>();
        downloads.setAsyncHandler(q -> download).join();
        downloads.onEvent(Message.event(MessageType.DOWNLOAD_STARTED, new BodyWriter().i64(14)
                .string("https://example.invalid/file").string("https://example.invalid/file")
                .string("").string("application/octet-stream").string("synthetic.bin").i64(16).toBytes()));
        check("pending download decision is not listed as started", downloads.list().isEmpty() && downloadHost.replies(MessageType.DOWNLOAD_DECISION).isEmpty());
        download.complete(DownloadDecision.cancel());
        check("download cancel result preserves original ID", id(downloadHost.replies(MessageType.DOWNLOAD_DECISION).get(0)) == 14 && downloads.list().isEmpty());

        Host authHost = new Host();
        Network network = new Network(authHost::send);
        CompletableFuture<AuthCredentials> auth = new CompletableFuture<>();
        network.setAsyncAuthHandler(q -> auth).join();
        network.onEvent(Message.event(MessageType.NET_AUTH, new BodyWriter().i64(15)
                .string("https://example.invalid").u8(0).string("example.invalid").i32(443)
                .string("Synthetic realm").string("basic").toBytes()));
        check("pending auth does not reply prematurely", authHost.replies(MessageType.NET_AUTH_RESULT).isEmpty());
        auth.cancel(false);
        var authReply = authHost.replies(MessageType.NET_AUTH_RESULT).get(0).reader();
        check("cancelled auth sends no credentials", authReply.i64() == 15 && authReply.u8() == 0
                && authReply.string().isEmpty() && authReply.string().isEmpty());
        dialogs.close(); defaults.close(); permissions.close(); downloads.close(); network.closeCallbacks();
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
