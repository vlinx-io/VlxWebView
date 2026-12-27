package io.vlinx.webview;

import io.vlinx.webview.callback.HandlerRegistration;
import io.vlinx.webview.protocol.BodyReader;
import io.vlinx.webview.protocol.BodyWriter;
import io.vlinx.webview.protocol.HostChannel;
import io.vlinx.webview.protocol.Message;
import io.vlinx.webview.protocol.MessageType;
import io.vlinx.webview.protocol.ProtocolException;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Fake HostChannel acceptance test for file dialog request priority, single reply, and cancellation; does not open native or toolkit windows. */
public final class FileDialogAcceptance {
    private static int checks;
    @FunctionalInterface private interface Action { void run() throws Exception; }

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        checks++;
        System.out.println("PASS " + name);
    }
    private static void rejects(String name, Class<? extends Throwable> expected, Action action) throws Exception {
        try { action.run(); }
        catch (Throwable error) {
            while ((error instanceof ExecutionException || error instanceof java.util.concurrent.CompletionException)
                    && error.getCause() != null) error = error.getCause();
            if (!expected.isInstance(error)) throw new AssertionError(name, error);
            check(name, true);
            return;
        }
        throw new AssertionError(name + ": not rejected");
    }
    private static void await(CompletableFuture<?> future) throws Exception { future.get(2, TimeUnit.SECONDS); }
    private static FileDialogRequest request(long id) {
        return new FileDialogRequest(id, FileDialogRequest.Mode.OPEN, "", "", List.of());
    }
    private record Reply(long id, List<String> paths) { }
    private static final class Peer implements HostChannel {
        final Queue<CompletableFuture<Message>> configResponses = new ConcurrentLinkedQueue<>();
        final List<Message> commands = new ArrayList<>();
        final List<Reply> replies = new ArrayList<>();
        CompletableFuture<Message> deferConfiguration() {
            CompletableFuture<Message> future = new CompletableFuture<>();
            configResponses.add(future);
            return future;
        }
        @Override public synchronized CompletableFuture<Message> send(int type, byte[] body) {
            commands.add(new Message(type, commands.size() + 1, body.clone()));
            if (type == MessageType.FILE_DIALOG_CONFIG) {
                CompletableFuture<Message> deferred = configResponses.poll();
                if (deferred != null) return deferred;
            } else if (type == MessageType.FILE_DIALOG_RESULT) {
                BodyReader reader = new BodyReader(body);
                long id = reader.i64();
                int count = reader.i32();
                List<String> paths = new ArrayList<>();
                for (int i = 0; i < count; i++) paths.add(reader.string());
                replies.add(new Reply(id, List.copyOf(paths)));
            } else throw new AssertionError("Unexpected non-file-dialog command");
            return CompletableFuture.completedFuture(new Message(MessageType.OK, 1, new byte[0]));
        }
    }
    private static void manualAndValues() throws Exception {
        Peer peer = new Peer();
        try (FileDialogHandlers handlers = new FileDialogHandlers(peer)) {
            handlers.dispatch(request(1));
            check("no handler retains manual reply", peer.replies.isEmpty());
            await(handlers.complete(1, List.of(Path.of("synthetic-selection"))));
            check("manual reply carries original request and converts to absolute path", peer.replies.equals(List.of(
                    new Reply(1, List.of(Path.of("synthetic-selection").toAbsolutePath().toString())))));
            rejects("duplicate manual reply rejected", IllegalStateException.class, () -> await(handlers.complete(1, List.of())));
            handlers.dispatch(request(1));
            handlers.dispatch(request(0 + 2));
            check("duplicate request does not recreate already-replied request", peer.replies.size() == 1);
            rejects("single-select rejects multiple paths without consuming request", IllegalArgumentException.class,
                    () -> handlers.complete(2, List.of(Path.of("one"), Path.of("two"))));
            await(handlers.complete(2, List.of()));
            check("empty list replies as cancel", peer.replies.get(1).paths.isEmpty());
            handlers.dispatch(new FileDialogRequest(3, FileDialogRequest.Mode.OPEN_MULTIPLE, "", "", List.of()));
            await(handlers.complete(3, List.of(Path.of("one"), Path.of("two"))));
            check("multi-select mode preserves both paths", peer.replies.get(2).paths.size() == 2);
        }
        ArrayList<FileDialogRequest.Filter> filters = new ArrayList<>();
        filters.add(new FileDialogRequest.Filter(".txt", "txt", "Text"));
        FileDialogRequest snapshot = new FileDialogRequest(10, FileDialogRequest.Mode.OPEN, "", "", filters);
        filters.clear();
        check("filters are an immutable point-in-time snapshot", snapshot.filters().size() == 1);
        rejects("filters list is unmodifiable", UnsupportedOperationException.class, () -> snapshot.filters().clear());
        rejects("request id must be positive", IllegalArgumentException.class,
                () -> new FileDialogRequest(0, FileDialogRequest.Mode.OPEN, "", "", List.of()));
    }
    private static void selectionAndReadiness() throws Exception {
        Peer peer = new Peer();
        AtomicInteger defaults = new AtomicInteger();
        AtomicInteger explicit = new AtomicInteger();
        try (FileDialogHandlers handlers = new FileDialogHandlers(peer)) {
            CompletableFuture<Message> ready = peer.deferConfiguration();
            HandlerRegistration registration = handlers.registerDefault(new Object(), r -> {
                defaults.incrementAndGet(); return CompletableFuture.completedFuture(List.of());
            });
            check("ready waits for host configuration ACK", !registration.ready().isDone());
            ready.complete(new Message(MessageType.OK, 1, new byte[0]));
            await(registration.ready());
            check("ready confirms configuration only without waiting for selection", peer.replies.isEmpty());
            await(handlers.setHandler(r -> { explicit.incrementAndGet(); return CompletableFuture.completedFuture(List.of()); }));
            handlers.dispatch(request(1));
            check("explicit app handler takes precedence over default", explicit.get() == 1 && defaults.get() == 0 && peer.replies.size() == 1);
            await(handlers.setHandler(null));
            handlers.dispatch(request(2));
            check("clearing explicit handler restores default", defaults.get() == 1 && peer.replies.size() == 2);
            registration.close(); registration.close();
            handlers.dispatch(request(3));
            check("default unregistration is idempotent and stops invocations", defaults.get() == 1 && peer.replies.size() == 2);
            await(handlers.complete(3, List.of()));
            await(handlers.setTimeout(Duration.ofMillis(25)));
            Message timeout = peer.commands.get(peer.commands.size() - 1);
            BodyReader body = timeout.reader();
            check("timeout configuration uses separate op and milliseconds", timeout.type() == MessageType.FILE_DIALOG_CONFIG && body.u8() == 1 && body.i64() == 25);
            rejects("zero timeout rejected", IllegalArgumentException.class, () -> handlers.setTimeout(Duration.ZERO));
            rejects("sub-millisecond timeout rejected", IllegalArgumentException.class, () -> handlers.setTimeout(Duration.ofNanos(1)));
            rejects("timeout exceeding host range rejected", IllegalArgumentException.class,
                    () -> handlers.setTimeout(Duration.ofMillis(1L + Integer.MAX_VALUE)));
        }
    }
    private static void pendingLifecycle() throws Exception {
        Peer peer = new Peer();
        List<CompletableFuture<List<Path>>> choices = new ArrayList<>();
        FileDialogHandlers handlers = new FileDialogHandlers(peer);
        await(handlers.setHandler(r -> {
            CompletableFuture<List<Path>> choice = new CompletableFuture<>(); choices.add(choice); return choice;
        }));
        handlers.dispatch(request(1)); handlers.dispatch(request(2));
        check("both pending stages are registered without waiting", choices.size() == 2 && peer.replies.isEmpty());
        choices.get(1).complete(List.of(Path.of("two")));
        choices.get(0).complete(List.of(Path.of("one")));
        check("out-of-order async replies preserve request identity", peer.replies.get(0).id == 2 && peer.replies.get(1).id == 1);
        handlers.dispatch(request(3)); handlers.invalidate(3);
        check("host invalidation cancels UI future without sending stale result", choices.get(2).isCancelled() && peer.replies.size() == 2);
        rejects("manual reply rejected after host invalidation", IllegalStateException.class, () -> await(handlers.complete(3, List.of())));
        handlers.dispatch(request(4));
        await(handlers.complete(4, List.of()));
        check("preemptive manual reply shares single-reply table with async handler", choices.get(3).isCancelled() && peer.replies.size() == 3);
        handlers.dispatch(request(5));
        await(handlers.setHandler(r -> CompletableFuture.completedFuture(List.of())));
        check("replacing handler cancels old UI future and sends one cancel reply", choices.get(4).isCancelled()
                && peer.replies.size() == 4 && peer.replies.get(3).paths.isEmpty());
        await(handlers.setHandler(r -> { throw new IllegalStateException("synthetic callback error"); }));
        handlers.dispatch(request(6));
        check("throwing handler sends cancel", peer.replies.size() == 5 && peer.replies.get(4).paths.isEmpty());
        await(handlers.setHandler(r -> CompletableFuture.completedFuture(List.of(Path.of("a"), Path.of("b")))));
        handlers.dispatch(request(7));
        check("invalid async result sends cancel", peer.replies.size() == 6 && peer.replies.get(5).paths.isEmpty());
        CompletableFuture<List<Path>> closing = new CompletableFuture<>();
        await(handlers.setHandler(r -> closing)); handlers.dispatch(request(8)); handlers.close(); handlers.close();
        check("Browser close cancels unanswered requests without sending stale result", closing.isCancelled() && peer.replies.size() == 6);
        rejects("new default registration rejected after service close", IllegalStateException.class,
                () -> handlers.registerDefault(new Object(), r -> CompletableFuture.completedFuture(List.of())));
        rejects("configuration rejected after service close", IllegalStateException.class, () -> handlers.setHandler(null));
    }
    private static void configurationFailures() throws Exception {
        Peer peer = new Peer();
        AtomicInteger original = new AtomicInteger();
        try (FileDialogHandlers handlers = new FileDialogHandlers(peer)) {
            await(handlers.setHandler(r -> { original.incrementAndGet(); return CompletableFuture.completedFuture(List.of()); }));
            CompletableFuture<Message> failed = peer.deferConfiguration();
            CompletableFuture<Void> replacement = handlers.setHandler(r -> CompletableFuture.completedFuture(List.of(Path.of("replacement"))));
            failed.complete(new Message(MessageType.ERROR, 1, new BodyWriter().string("synthetic config error").toBytes()));
            rejects("host configuration failure reported via ready", IOException.class, () -> await(replacement));
            handlers.dispatch(request(1));
            check("configuration failure restores previous successful app handler", original.get() == 1);
            CompletableFuture<Message> a = peer.deferConfiguration();
            CompletableFuture<Void> aReady = handlers.setHandler(r -> { throw new AssertionError("failed handler must not be restored"); });
            CompletableFuture<Message> b = peer.deferConfiguration();
            CompletableFuture<Void> bReady = handlers.setHandler(null);
            a.completeExceptionally(new IOException("synthetic prior config failure"));
            b.completeExceptionally(new IOException("synthetic subsequent config failure"));
            rejects("prior configuration failure retains actual failure", IOException.class, () -> await(aReady));
            rejects("subsequent removal failure retains actual failure", IOException.class, () -> await(bReady));
            handlers.dispatch(request(2));
            check("out-of-order configuration failure does not restore failed handler", original.get() == 2);
        }
        Peer defaultsPeer = new Peer(); Object owner = new Object(); AtomicInteger calls = new AtomicInteger();
        try (FileDialogHandlers handlers = new FileDialogHandlers(defaultsPeer)) {
            CompletableFuture<Message> a = defaultsPeer.deferConfiguration();
            HandlerRegistration old = handlers.registerDefault(owner, r -> { calls.incrementAndGet(); return CompletableFuture.completedFuture(List.of()); });
            CompletableFuture<Message> b = defaultsPeer.deferConfiguration();
            HandlerRegistration newer = handlers.registerDefault(owner, r -> CompletableFuture.completedFuture(List.of()));
            a.completeExceptionally(new IOException("old default config failure"));
            b.completeExceptionally(new IOException("new default config failure"));
            rejects("old default ready failure preserved", IOException.class, () -> await(old.ready()));
            rejects("replacement default ready failure preserved", IOException.class, () -> await(newer.ready()));
            handlers.dispatch(request(1));
            check("failed default replacement does not revive earlier failed registration", calls.get() == 0 && defaultsPeer.replies.isEmpty());
            await(handlers.complete(1, List.of()));
        }
        Peer closePeer = new Peer();
        FileDialogHandlers closing = new FileDialogHandlers(closePeer);
        CompletableFuture<Message> pending = closePeer.deferConfiguration();
        HandlerRegistration token = closing.registerDefault(owner, r -> CompletableFuture.completedFuture(List.of()));
        closing.close();
        check("close cancels pending ready future", token.ready().isCancelled());
        pending.complete(new Message(MessageType.OK, 1, new byte[0])); token.close();
        check("late config ACK does not revive closed registration", closePeer.replies.isEmpty());
        Peer wrongPeer = new Peer();
        try (FileDialogHandlers handlers = new FileDialogHandlers(wrongPeer)) {
            CompletableFuture<Message> wrong = wrongPeer.deferConfiguration();
            CompletableFuture<Void> ready = handlers.setHandler(r -> CompletableFuture.completedFuture(List.of()));
            wrong.complete(new Message(MessageType.BOOL_RESULT, 1, new byte[]{1}));
            rejects("ready rejects unexpected response type", ProtocolException.class, () -> await(ready));
        }
    }
    public static void main(String[] args) throws Exception {
        manualAndValues(); selectionAndReadiness(); pendingLifecycle(); configurationFailures();
        System.out.println("RESULT passed=" + checks + " failed=0");
    }
}
