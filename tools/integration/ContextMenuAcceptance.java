package io.vlinx.webview;

import io.vlinx.webview.callback.HandlerRegistration;
import io.vlinx.webview.menu.ContextMenu;
import io.vlinx.webview.menu.ContextMenuItemType;
import io.vlinx.webview.menu.ContextMenuRequest;
import io.vlinx.webview.menu.ContextMenus;
import io.vlinx.webview.menu.MenuChoice;
import io.vlinx.webview.protocol.BodyReader;
import io.vlinx.webview.protocol.BodyWriter;
import io.vlinx.webview.protocol.HostChannel;
import io.vlinx.webview.protocol.Message;
import io.vlinx.webview.protocol.MessageType;
import io.vlinx.webview.protocol.ProtocolException;
import io.vlinx.webview.ui.Point;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** Controlled fake HostChannel checking menu request identity, config rollback, and one-shot invalidation without launching CEF or toolkit windows. */
public final class ContextMenuAcceptance {
    private static int checks;
    @FunctionalInterface private interface Action { void run() throws Exception; }
    private static void check(String name, boolean condition) {
        if (!condition) throw new AssertionError(name);
        checks++;
        System.out.println("PASS " + name);
    }
    private static void await(CompletableFuture<?> future) throws Exception { future.get(2, TimeUnit.SECONDS); }
    private static void rejects(String name, Class<? extends Throwable> expected, Action action) throws Exception {
        try { action.run(); }
        catch (Throwable error) {
            while ((error instanceof ExecutionException || error instanceof java.util.concurrent.CompletionException)
                    && error.getCause() != null) error = error.getCause();
            if (!expected.isInstance(error)) throw new AssertionError(name, error);
            check(name, true); return;
        }
        throw new AssertionError(name + ": not rejected");
    }
    private record Reply(long id, int command, int flags, long generation) { }
    private static final class Peer implements HostChannel {
        final List<Message> commands = new ArrayList<>();
        final List<Reply> replies = new ArrayList<>();
        final Queue<CompletableFuture<Message>> configurations = new ConcurrentLinkedQueue<>();
        long generation = 1;
        boolean legacyEmptyAck;
        boolean failNextSend;
        CompletableFuture<Message> defer() {
            CompletableFuture<Message> future = new CompletableFuture<>(); configurations.add(future); return future;
        }
        Message ack() { return new Message(MessageType.OK, 1, new BodyWriter().i64(++generation).toBytes()); }
        @Override public synchronized CompletableFuture<Message> send(int type, byte[] body) {
            commands.add(new Message(type, commands.size() + 1, body.clone()));
            if (type == MessageType.MENU_CONFIG || type == MessageType.MENU_CONFIG_V2) {
                if (failNextSend) { failNextSend = false; throw new IllegalStateException("synthetic send failure"); }
                CompletableFuture<Message> future = configurations.poll();
                if (future != null) return future;
                return CompletableFuture.completedFuture(legacyEmptyAck
                        ? new Message(MessageType.OK, 1, new byte[0]) : ack());
            }
            if (type != MessageType.MENU_RESULT) throw new AssertionError("non-menu command");
            BodyReader reader = new BodyReader(body);
            long id = reader.i64(); int command = reader.i32(), flags = reader.i32();
            long generation = reader.remaining() == 0 ? 0 : reader.i64();
            replies.add(new Reply(id, command, flags, generation));
            return CompletableFuture.completedFuture(new Message(MessageType.OK, 1, new byte[0]));
        }
        long configCount() { return commands.stream().filter(m -> m.type() != MessageType.MENU_RESULT).count(); }
    }
    private static BodyWriter item(BodyWriter body, int command, int type, boolean enabled, boolean visible, int children) {
        return body.i32(command).string("&Item " + command).i32(type)
                .u8(enabled ? 1 : 0).u8(0).u8(visible ? 1 : 0).i32(children);
    }
    private static Message menu(long id, long generation) {
        BodyWriter body = new BodyWriter().i64(id).i32(5);
        item(body, 200, 1, true, true, 0);
        item(body, 201, 1, false, true, 0);
        item(body, 202, 4, true, true, 0);
        item(body, 203, 5, false, true, 1); item(body, 204, 1, true, true, 0);
        item(body, 205, 5, true, true, 1); item(body, 206, 2, true, true, 0);
        if (generation != 0) body.i64(generation).i32(-7).i32(11);
        return new Message(MessageType.CONTEXT_MENU_MODEL, 0, body.toBytes());
    }
    private static void legacyAndIdentity() throws Exception {
        Peer peer = new Peer(); peer.legacyEmptyAck = true;
        AtomicReference<Consumer<MenuChoice>> reply = new AtomicReference<>();
        AtomicReference<ContextMenu> shown = new AtomicReference<>();
        try (ContextMenus menus = new ContextMenus(peer)) {
            await(menus.provideModel(true));
            await(menus.setAsyncHandler((model, completion) -> { shown.set(model); reply.set(completion); }));
            menus.onEvent(menu(1, 0));
            check("legacy model preserves nested submenu", shown.get().items().size() == 5 && shown.get().items().get(4).items().size() == 1);
            rejects("model item list is unmodifiable", UnsupportedOperationException.class, () -> shown.get().items().clear());
            rejects("nested item list is unmodifiable", UnsupportedOperationException.class, () -> shown.get().items().get(4).items().clear());
            check("menu preserves raw localized text and strips mnemonic", shown.get().items().get(0).rawText().equals("&Item 200") && shown.get().items().get(0).text().equals("Item 200"));
            reply.get().accept(MenuChoice.select(200, 2)); reply.get().accept(MenuChoice.cancel());
            check("legacy duplicate Consumer calls send original selection once", peer.replies.equals(List.of(new Reply(1, 200, 2, 0))));
            menus.onEvent(menu(1, 0));
            check("replaying old model does not create a new reply", peer.replies.size() == 1);
            menus.onEvent(menu(2, 0)); Consumer<MenuChoice> old = reply.get();
            menus.onEvent(menu(3, 0)); old.accept(MenuChoice.select(200));
            check("legacy host replacement explicitly cancels old callback", peer.replies.get(1).equals(new Reply(2, -1, 0, 0)) && peer.replies.size() == 2);
            reply.get().accept(null);
            check("null choice converts to a single cancel", peer.replies.get(2).command == -1);
        }
        rejects("target generation must be positive", IllegalArgumentException.class,
                () -> new ContextMenuRequest(new ContextMenu(1, List.of()), 0, Point.of(0, 0)));
        rejects("request id must be positive", IllegalArgumentException.class,
                () -> new ContextMenuRequest(new ContextMenu(0, List.of()), 1, Point.of(0, 0)));
    }
    private static void defaultsAndOwnership() throws Exception {
        Peer peer = new Peer(); AtomicInteger defaults = new AtomicInteger(), explicit = new AtomicInteger();
        AtomicReference<ContextMenuRequest> shown = new AtomicReference<>();
        try (ContextMenus menus = new ContextMenus(peer)) {
            CompletableFuture<Message> ack = peer.defer();
            Object owner = new Object();
            HandlerRegistration registration = menus.registerDefaultHandler(owner, request -> {
                shown.set(request); defaults.incrementAndGet(); return CompletableFuture.completedFuture(MenuChoice.select(206));
            });
            check("ready awaits real config ACK without toggling model state yet", !registration.ready().isDone() && !menus.isModelProvided());
            ack.complete(peer.ack()); await(registration.ready());
            check("default registration requests model after ACK without showing menu", menus.isModelProvided() && shown.get() == null);
            menus.onEvent(menu(1, peer.generation));
            check("request carries logical position and generation", shown.get().positionInWidget().equals(Point.of(-7, 11)) && shown.get().targetGeneration() == peer.generation);
            check("nested selectable item reply carries generation", peer.replies.get(0).equals(new Reply(1, 206, 0, peer.generation)));
            await(menus.setAsyncRequestHandler(request -> { explicit.incrementAndGet(); return CompletableFuture.completedFuture(MenuChoice.cancel()); }));
            menus.onEvent(menu(2, peer.generation));
            check("explicit async handler takes precedence over default", defaults.get() == 1 && explicit.get() == 1);
            await(menus.setAsyncRequestHandler(null)); menus.onEvent(menu(3, peer.generation));
            check("clearing explicit handler restores default", defaults.get() == 2);
            await(menus.provideModel(false));
            check("explicit provideModel(false) overrides default demand", !menus.isModelProvided());
            await(menus.provideModel(true));
            HandlerRegistration replacement = menus.registerDefaultHandler(owner, request -> CompletableFuture.completedFuture(MenuChoice.cancel()));
            await(replacement.ready()); long before = peer.configCount();
            registration.close(); registration.close();
            check("closing old owner token does not revoke replacement or resend config", peer.configCount() == before && menus.isModelProvided());
            menus.onEvent(menu(4, peer.generation));
            check("replacement registration for same owner handles requests", peer.replies.get(3).command == -1 && defaults.get() == 2);
            replacement.close();
            check("removing last default preserves explicit provideModel(true)", menus.isModelProvided());
        }
        Peer pendingPeer = new Peer();
        try (ContextMenus menus = new ContextMenus(pendingPeer)) {
            CompletableFuture<Message> config = pendingPeer.defer();
            HandlerRegistration token = menus.registerDefaultHandler(new Object(), request -> CompletableFuture.completedFuture(MenuChoice.cancel()));
            token.close(); check("closing while config is in-flight cancels ready", token.ready().isCancelled());
            config.complete(pendingPeer.ack());
            check("in-flight close ultimately revokes host model demand", !menus.isModelProvided());
        }
    }
    private static void rollbackAndOrdering() throws Exception {
        Peer peer = new Peer(); AtomicInteger good = new AtomicInteger(), bad = new AtomicInteger();
        try (ContextMenus menus = new ContextMenus(peer)) {
            await(menus.setAsyncRequestHandler(request -> { good.incrementAndGet(); return CompletableFuture.completedFuture(MenuChoice.cancel()); }));
            CompletableFuture<Message> first = peer.defer();
            CompletableFuture<Void> change = menus.setAsyncRequestHandler(request -> { bad.incrementAndGet(); return CompletableFuture.completedFuture(MenuChoice.cancel()); });
            long count = peer.configCount(); CompletableFuture<Void> queued = menus.setHandlerTimeout(Duration.ofMillis(99));
            check("config serialization waits for prior ACK before sending next", peer.configCount() == count && !queued.isDone());
            first.complete(new Message(MessageType.ERROR, 1, new BodyWriter().string("synthetic rejected").toBytes()));
            rejects("host config error reported via future", IOException.class, () -> await(change)); await(queued);
            menus.onEvent(menu(1, peer.generation));
            check("failed config does not replace previous handler", good.get() == 1 && bad.get() == 0 && menus.isModelProvided());
            peer.failNextSend = true;
            rejects("synchronous send exception preserves previous config", IllegalStateException.class, () -> await(menus.provideModel(false)));
            check("failed send does not commit local model state", menus.isModelProvided());
            CompletableFuture<Message> malformed = peer.defer(); CompletableFuture<Void> configure = menus.setHandlerTimeout(Duration.ofMillis(100));
            malformed.complete(new Message(MessageType.OK, 1, new byte[0]));
            rejects("empty V2 ACK rejected as capability confirmation", ProtocolException.class, () -> await(configure));
            CompletableFuture<Message> wrong = peer.defer(); CompletableFuture<Void> changed = menus.provideModel(false);
            wrong.complete(new Message(MessageType.BOOL_RESULT, 1, new byte[]{1}));
            rejects("unexpected response type rejected rather than succeeding", ProtocolException.class, () -> await(changed));
            check("invalid ACK preserves previous local state", menus.isModelProvided());
            long oldGeneration = peer.generation;
            await(menus.setHandlerTimeout(Duration.ofMillis(101))); menus.onEvent(menu(2, oldGeneration));
            check("ACK generation filters stale queued models", good.get() == 1);
            menus.onEvent(menu(3, peer.generation));
            check("new generation model is still consumed", good.get() == 2);
            rejects("zero menu timeout rejected", IllegalArgumentException.class, () -> menus.setHandlerTimeout(Duration.ZERO));
            rejects("sub-millisecond menu timeout rejected", IllegalArgumentException.class, () -> menus.setHandlerTimeout(Duration.ofNanos(1)));
            rejects("timeout exceeding host millisecond range rejected", IllegalArgumentException.class, () -> menus.setHandlerTimeout(Duration.ofMillis((long) Integer.MAX_VALUE + 1)));
        }
    }
    private static void cancellationAndMembership() throws Exception {
        Peer peer = new Peer(); AtomicReference<CompletableFuture<MenuChoice>> pending = new AtomicReference<>();
        ContextMenus menus = new ContextMenus(peer);
        HandlerRegistration registration = menus.registerDefaultHandler(new Object(), request -> {
            CompletableFuture<MenuChoice> future = new CompletableFuture<>(); pending.set(future); return future;
        }); await(registration.ready());
        menus.onEvent(menu(1, peer.generation)); CompletableFuture<MenuChoice> first = pending.get();
        menus.invalidate(1, peer.generation + 1);
        check("foreign generation invalidation does not cancel active request", !first.isDone());
        menus.invalidate(1, peer.generation);
        check("host invalidation cancels display future without replying", first.isCancelled() && peer.replies.isEmpty());
        menus.onEvent(menu(1, peer.generation));
        check("replaying invalidated model does not resurrect request", pending.get() == first);
        menus.invalidate(2, peer.generation); menus.onEvent(menu(2, peer.generation));
        check("pre-invalidated queued model does not resurrect", pending.get() == first);
        menus.onEvent(menu(3, peer.generation)); CompletableFuture<MenuChoice> third = pending.get(); registration.close();
        check("closing default registration cancels in-flight and sends one cancel", third.isCancelled() && peer.replies.size() == 1 && peer.replies.get(0).id == 3 && peer.replies.get(0).command == -1);
        await(menus.setAsyncRequestHandler(request -> {
            CompletableFuture<MenuChoice> future = new CompletableFuture<>(); pending.set(future); return future;
        }));
        menus.onEvent(menu(4, peer.generation)); CompletableFuture<MenuChoice> fourth = pending.get();
        menus.onEvent(menu(5, peer.generation));
        check("versioned replacement cancels old stage without sending stale selection", fourth.isCancelled() && peer.replies.size() == 1);
        pending.get().complete(MenuChoice.select(201));
        check("disabled item converts to cancel", peer.replies.get(1).command == -1);
        menus.onEvent(menu(6, peer.generation)); pending.get().complete(MenuChoice.select(204));
        check("child of disabled submenu is rejected", peer.replies.get(2).command == -1);
        menus.onEvent(menu(7, peer.generation)); pending.get().complete(MenuChoice.select(202));
        check("separator cannot be selected as command", peer.replies.get(3).command == -1);
        menus.onEvent(menu(8, peer.generation)); pending.get().complete(MenuChoice.select(999));
        check("command absent from current menu is rejected", peer.replies.get(4).command == -1);
        menus.onEvent(menu(9, peer.generation)); pending.get().completeExceptionally(new IOException("synthetic handler failure"));
        check("async handler exception cancels once", peer.replies.get(5).command == -1);
        menus.onEvent(menu(10, peer.generation)); CompletableFuture<MenuChoice> last = pending.get(); menus.close(); menus.close();
        check("close cancels stage without replying to closed host", last.isCancelled() && peer.replies.size() == 6);
        rejects("configuring after close fails", IllegalStateException.class, () -> await(menus.provideModel(true)));
        Peer other = new Peer();
        try (ContextMenus service = new ContextMenus(other)) {
            await(service.setAsyncRequestHandler(request -> { service.close(); return new CompletableFuture<>(); }));
            service.onEvent(menu(1, other.generation));
            check("re-entrant close inside handler sends no reply", other.replies.isEmpty());
        }
    }
    private static void racesAndMalformed() throws Exception {
        Peer peer = new Peer(); AtomicReference<Consumer<MenuChoice>> reply = new AtomicReference<>();
        try (ContextMenus menus = new ContextMenus(peer)) {
            await(menus.provideModel(true)); await(menus.setAsyncHandler((menu, completion) -> reply.set(completion)));
            menus.onEvent(menu(1, peer.generation)); CountDownLatch start = new CountDownLatch(1);
            Thread a = new Thread(() -> { try { start.await(); reply.get().accept(MenuChoice.select(200)); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } });
            Thread b = new Thread(() -> { try { start.await(); reply.get().accept(MenuChoice.cancel()); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } });
            a.start(); b.start(); start.countDown(); a.join(2000); b.join(2000);
            check("concurrent select/cancel race produces at most one reply", !a.isAlive() && !b.isAlive() && peer.replies.size() == 1);
            rejects("negative item count rejected", ProtocolException.class, () -> menus.onEvent(new Message(MessageType.CONTEXT_MENU_MODEL, 0, new BodyWriter().i64(2).i32(-1).toBytes())));
            rejects("excessive item count rejected", ProtocolException.class, () -> menus.onEvent(new Message(MessageType.CONTEXT_MENU_MODEL, 0, new BodyWriter().i64(2).i32(4097).toBytes())));
            BodyWriter invalid = new BodyWriter().i64(2).i32(1); item(invalid, 1, 6, true, true, 0);
            rejects("unknown menu item type rejected", ProtocolException.class, () -> menus.onEvent(new Message(MessageType.CONTEXT_MENU_MODEL, 0, invalid.toBytes())));
            BodyWriter nonSub = new BodyWriter().i64(2).i32(1); item(nonSub, 1, 1, true, true, 1); item(nonSub, 2, 1, true, true, 0);
            rejects("non-submenu carrying children rejected", ProtocolException.class, () -> menus.onEvent(new Message(MessageType.CONTEXT_MENU_MODEL, 0, nonSub.toBytes())));
            BodyWriter deep = new BodyWriter().i64(2).i32(1);
            for (int i = 0; i < 8; i++) item(deep, i, 5, true, true, 1);
            item(deep, 9, 1, true, true, 0);
            rejects("depth-9 model rejected rather than silently truncated", ProtocolException.class, () -> menus.onEvent(new Message(MessageType.CONTEXT_MENU_MODEL, 0, deep.toBytes())));
            rejects("truncated trailing suffix rejected", ProtocolException.class, () -> menus.onEvent(new Message(MessageType.CONTEXT_MENU_MODEL, 0, new BodyWriter().i64(2).i32(0).i64(1).toBytes())));
        }
        Peer versioned = new Peer(); AtomicInteger calls = new AtomicInteger();
        try (ContextMenus menus = new ContextMenus(versioned)) {
            await(menus.setAsyncRequestHandler(request -> { calls.incrementAndGet(); return CompletableFuture.completedFuture(MenuChoice.cancel()); }));
            menus.onEvent(menu(1, 0));
            check("versioned handler rejects legacy event without forging coordinates", calls.get() == 0 && versioned.replies.size() == 1 && versioned.replies.get(0).command == -1);
        }
    }
    public static void main(String[] args) throws Exception {
        legacyAndIdentity(); defaultsAndOwnership(); rollbackAndOrdering(); cancellationAndMembership(); racesAndMalformed();
        System.out.println("CHECKS " + checks + " FAILURES 0");
    }
}
