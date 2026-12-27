package io.vlinx.webview.menu;

import io.vlinx.webview.callback.HandlerRegistration;
import io.vlinx.webview.protocol.BodyReader;
import io.vlinx.webview.protocol.BodyWriter;
import io.vlinx.webview.protocol.HostChannel;
import io.vlinx.webview.protocol.Message;
import io.vlinx.webview.protocol.MessageType;
import io.vlinx.webview.protocol.ProtocolException;
import io.vlinx.webview.protocol.Results;
import io.vlinx.webview.ui.Point;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Manages context menu handling and request lifecycle for a {@code Browser} instance.
 *
 * <p>{@link #setAsyncHandler(BiConsumer)} preserves the legacy {@code (ContextMenu, Consumer<MenuChoice>)}
 * callback shape, while {@link #setAsyncRequestHandler(Function)} exposes logical widget coordinates
 * and target configuration generation for each host request. Handlers are invoked on the Browser
 * callback event thread and must return an asynchronous stage immediately or dispatch UI rendering
 * onto the toolkit thread; this service never blocks waiting on the returned stage.
 *
 * <p>An explicit application handler takes precedence over registered toolkit defaults. An explicit
 * {@link #provideModel(boolean)} setting takes precedence over default handler model requirements;
 * when not explicitly set, registering a request handler or default handler automatically requests
 * the menu model from the host. Configuration updates are serialized and committed locally only
 * after host acknowledgment. Changing configuration revokes in-flight menus; upon revocation,
 * navigation, timeout, or close, cancellable stages are canceled and stale choices are dropped.
 */
public final class ContextMenus implements AutoCloseable {
    private static final Logger LOGGER = Logger.getLogger(ContextMenus.class.getName());
    private static final int MAX_ITEMS = 4096;
    private static final int MAX_DEPTH = 8;
    private final HostChannel channel;
    private final ArrayDeque<Change> changes = new ArrayDeque<>();
    private final Map<Long, Pending> pending = new HashMap<>();
    private State state = new State(null, null, List.of(), 120_000, false);
    private volatile boolean modelProvided;
    private boolean configuring;
    private boolean closed;
    private long lastRequestId;
    private long configuredGeneration;

    public ContextMenus(HostChannel channel) {
        this.channel = Objects.requireNonNull(channel, "channel");
    }

    /** Explicitly configures whether the host should send menu models; completes once acknowledged by the host. */
    public CompletableFuture<Void> provideModel(boolean provide) {
        return configure(s -> new State(provide, s.explicit, s.defaults, s.timeoutMillis, s.versioned));
    }

    /** Returns the most recent host-acknowledged model provision state. */
    public boolean isModelProvided() { return modelProvided; }

    /** Sets a synchronous application handler; passing {@code null} clears it and falls back to any active default registration. */
    public CompletableFuture<Void> setHandler(ContextMenuHandler handler) {
        return setAsyncHandler(handler == null ? null : (menu, reply) -> reply.accept(handler.onShow(menu)));
    }

    /** Sets a legacy asynchronous reply handler; the reply {@link Consumer} sends at most one choice per request. */
    public CompletableFuture<Void> setAsyncHandler(BiConsumer<ContextMenu, Consumer<MenuChoice>> handler) {
        Entry entry = handler == null ? null : new Entry(null, null, handler);
        return configure(s -> new State(s.applicationModel, entry, s.defaults, s.timeoutMillis, s.versioned));
    }

    /** Sets an asynchronous request handler receiving position and target generation; passing {@code null} clears the explicit handler. */
    public CompletableFuture<Void> setAsyncRequestHandler(
            Function<ContextMenuRequest, ? extends CompletionStage<MenuChoice>> handler) {
        Entry entry = handler == null ? null : new Entry(null, handler, null);
        return configure(s -> new State(s.applicationModel, entry, s.defaults, s.timeoutMillis, true));
    }

    /**
     * Registers a default display handler keyed by {@code owner}, with the most recent active
     * registration taking precedence. Closing the returned registration revokes only that entry;
     * {@link HandlerRegistration#ready()} confirms host configuration, not menu display.
     */
    public HandlerRegistration registerDefaultHandler(Object owner,
            Function<ContextMenuRequest, ? extends CompletionStage<MenuChoice>> handler) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(handler, "handler");
        Entry entry = new Entry(owner, handler, null);
        CompletableFuture<Void> ready = configure(s -> {
            List<Entry> defaults = new ArrayList<>(s.defaults);
            if (!entry.revoked) {
                defaults.removeIf(existing -> existing.owner == owner);
                defaults.add(entry);
            }
            return new State(s.applicationModel, s.explicit, List.copyOf(defaults), s.timeoutMillis, true);
        });
        entry.ready = ready;
        return new HandlerRegistration() {
            @Override public CompletableFuture<Void> ready() { return ready; }
            @Override public void close() { unregister(entry); }
        };
    }

    /** Configures the host menu request timeout (1..2147483647 ms); updating configuration revokes in-flight menus. */
    public CompletableFuture<Void> setHandlerTimeout(Duration timeout) {
        Objects.requireNonNull(timeout, "timeout");
        long millis;
        try { millis = timeout.toMillis(); }
        catch (ArithmeticException error) { throw new IllegalArgumentException("Menu timeout out of range", error); }
        if (millis <= 0 || millis > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Menu timeout must be between 1 and 2147483647 milliseconds");
        }
        return configure(s -> new State(s.applicationModel, s.explicit, s.defaults, millis, true));
    }

    private CompletableFuture<Void> configure(UnaryOperator<State> update) {
        Change change = new Change(update);
        boolean start;
        synchronized (this) {
            if (closed) return CompletableFuture.failedFuture(new IllegalStateException("Context menu service is already closed"));
            changes.addLast(change);
            start = !configuring;
            if (start) configuring = true;
        }
        if (start) sendConfiguration(change);
        return change.result;
    }

    private void sendConfiguration(Change change) {
        State candidate;
        synchronized (this) {
            if (closed || changes.peekFirst() != change) return;
            candidate = change.update.apply(state);
        }
        boolean unchanged;
        long currentGeneration;
        synchronized (this) { unchanged = candidate.equals(state); currentGeneration = configuredGeneration; }
        if (unchanged) {
            finishConfiguration(change, candidate, modelProvided, currentGeneration, null, false);
            return;
        }
        boolean provide = candidate.providesModel();
        int type = candidate.versioned ? MessageType.MENU_CONFIG_V2 : MessageType.MENU_CONFIG;
        BodyWriter writer = new BodyWriter().u8(provide ? 1 : 0);
        if (candidate.versioned) writer.i64(candidate.timeoutMillis);
        try {
            channel.send(type, writer.toBytes()).whenComplete((response, error) -> {
                Throwable failure = error;
                long generation = 0;
                if (failure == null) {
                    try {
                        Results.ok(response);
                        if (response.type() != MessageType.OK) {
                            throw new ProtocolException("Menu configuration did not receive an OK response");
                        }
                        BodyReader ack = response.reader();
                        if (ack.remaining() != 0 || candidate.versioned) {
                            if (ack.remaining() != 8 || (generation = ack.i64()) <= 0) {
                                throw new ProtocolException("Menu configuration acknowledgment is missing a valid target generation");
                            }
                        }
                    } catch (Throwable invalidResponse) { failure = invalidResponse; }
                }
                finishConfiguration(change, candidate, provide, generation, failure, true);
            });
        } catch (Throwable error) { finishConfiguration(change, candidate, provide, 0, error, true); }
    }

    private void finishConfiguration(Change change, State candidate, boolean provide, long generation, Throwable error, boolean sent) {
        List<Pending> canceled = List.of();
        Change next;
        synchronized (this) {
            if (changes.peekFirst() != change) return;
            changes.removeFirst();
            if (closed) error = new IllegalStateException("Context menu service is already closed");
            else if (error == null) {
                state = candidate;
                modelProvided = provide;
                configuredGeneration = Math.max(configuredGeneration, generation);
                canceled = new ArrayList<>();
                if (sent) for (Pending item : pending.values()) {
                    if (generation == 0 || item.generation() < generation) canceled.add(item);
                }
                for (Pending item : canceled) pending.remove(item.menu.id());
            }
            next = changes.peekFirst();
            configuring = next != null;
        }
        // V2 configuration revokes pending requests on the host before ACKing; legacy hosts may still hold callbacks and require explicit cancellation.
        for (Pending item : canceled) {
            cancelStage(item);
            if (!candidate.versioned) sendReply(item, MenuChoice.cancel());
        }
        if (error == null) change.result.complete(null);
        else change.result.completeExceptionally(error);
        if (next != null) sendConfiguration(next);
    }

    private void unregister(Entry entry) {
        List<Pending> canceled = new ArrayList<>();
        synchronized (this) {
            if (entry.revoked) return;
            entry.revoked = true;
            pending.values().removeIf(item -> {
                if (item.entry != entry) return false;
                canceled.add(item);
                return true;
            });
        }
        if (entry.ready != null) entry.ready.cancel(false);
        for (Pending item : canceled) { cancelStage(item); sendReply(item, MenuChoice.cancel()); }
        configure(s -> new State(s.applicationModel, s.explicit,
                s.defaults.stream().filter(existing -> existing != entry).toList(), s.timeoutMillis, s.versioned));
    }

    /** Dispatches a menu model event from {@code Browser}; never blocks on UI futures. */
    public void onEvent(Message message) {
        BodyReader reader = message.reader();
        long id = reader.i64();
        if (id <= 0) throw new ProtocolException("Menu request ID must be positive");
        ContextMenu menu = new ContextMenu(id, readItems(reader, 0, new int[]{MAX_ITEMS}));
        ContextMenuRequest request = null;
        if (reader.remaining() != 0) {
            if (reader.remaining() != 16) throw new ProtocolException("Menu target generation and position fields are incomplete");
            long generation = reader.i64();
            if (generation <= 0) throw new ProtocolException("Menu target generation must be positive");
            request = new ContextMenuRequest(menu, generation, Point.of(reader.i32(), reader.i32()));
        }
        Pending item;
        List<Pending> replaced;
        synchronized (this) {
            if (closed || id <= lastRequestId) return;
            lastRequestId = id;
            if (request != null && request.targetGeneration() < configuredGeneration) return;
            replaced = new ArrayList<>(pending.values());
            pending.clear();
            Entry entry = state.selected();
            item = new Pending(menu, request, entry);
            pending.put(id, item);
        }
        // Versioned hosts revoke prior requests first; legacy hosts lack revocation events and require explicit cancellation.
        for (Pending previous : replaced) {
            cancelStage(previous);
            if (previous.request == null) sendReply(previous, MenuChoice.cancel());
        }
        if (item.entry == null || (item.entry.requestHandler != null && request == null)) {
            complete(item, MenuChoice.cancel());
            return;
        }
        try {
            if (item.entry.legacyHandler != null) {
                item.entry.legacyHandler.accept(menu, choice -> complete(item, choice));
                return;
            }
            CompletionStage<MenuChoice> stage = item.entry.requestHandler.apply(request);
            if (stage == null) { complete(item, MenuChoice.cancel()); return; }
            boolean current;
            synchronized (this) { item.stage = stage; current = pending.get(id) == item && !closed; }
            if (!current) { cancelStage(item); return; }
            stage.whenComplete((choice, error) -> complete(item, error == null ? choice : MenuChoice.cancel()));
        } catch (Throwable error) { complete(item, MenuChoice.cancel()); }
    }

    /** Host revocation terminates only the matching {@code requestId}/{@code generation} without sending stale replies. */
    public void invalidate(long id, long generation) {
        Pending item;
        synchronized (this) {
            item = pending.get(id);
            if (item != null && item.generation() != generation) return;
            lastRequestId = Math.max(lastRequestId, id);
            if (item == null) return;
            pending.remove(id);
        }
        cancelStage(item);
    }

    private void complete(Pending item, MenuChoice choice) {
        synchronized (this) {
            if (closed || pending.get(item.menu.id()) != item) return;
            pending.remove(item.menu.id());
        }
        MenuChoice actual = choice == null ? MenuChoice.cancel() : choice;
        if (actual.commandId() < -1 || (actual.commandId() >= 0
                && !selectable(item.menu.items(), actual.commandId(), true))) actual = MenuChoice.cancel();
        sendReply(item, actual);
    }

    private void sendReply(Pending item, MenuChoice choice) {
        BodyWriter writer = new BodyWriter().i64(item.menu.id()).i32(choice.commandId()).i32(choice.modifiers());
        if (item.request != null) writer.i64(item.request.targetGeneration());
        try {
            channel.send(MessageType.MENU_RESULT, writer.toBytes()).whenComplete((message, error) -> {
                if (error != null) LOGGER.log(Level.FINE, "Failed to deliver context menu reply", error);
                else {
                    try { Results.ok(message); }
                    catch (RuntimeException rejected) { LOGGER.log(Level.FINE, "Host rejected context menu reply", rejected); }
                }
            });
        } catch (Throwable error) { LOGGER.log(Level.FINE, "Failed to deliver context menu reply", error); }
    }

    private static boolean selectable(List<ContextMenuItem> items, int command, boolean parentEnabled) {
        for (ContextMenuItem item : items) {
            boolean enabled = parentEnabled && item.visible() && item.enabled();
            if (enabled && item.commandId() == command && (item.type() == ContextMenuItemType.ITEM
                    || item.type() == ContextMenuItemType.CHECKABLE_ITEM
                    || item.type() == ContextMenuItemType.RADIO_ITEM)) return true;
            if (selectable(item.items(), command, enabled)) return true;
        }
        return false;
    }

    private static void cancelStage(Pending item) {
        if (item.stage == null) return;
        try { item.stage.toCompletableFuture().cancel(false); }
        catch (RuntimeException unsupportedCancellation) {
            LOGGER.log(Level.FINE, "Context menu async result does not support cancellation", unsupportedCancellation);
        }
    }

    @Override public void close() {
        List<Pending> canceled;
        List<Change> abandoned;
        synchronized (this) {
            if (closed) return;
            closed = true;
            canceled = new ArrayList<>(pending.values());
            pending.clear();
            abandoned = new ArrayList<>(changes);
            changes.clear();
            configuring = false;
            modelProvided = false;
        }
        for (Pending item : canceled) cancelStage(item);
        for (Change change : abandoned) change.result.completeExceptionally(new IllegalStateException("Context menu service is already closed"));
    }

    private static List<ContextMenuItem> readItems(BodyReader reader, int depth, int[] budget) {
        int count = reader.i32();
        if (count < 0 || count > budget[0] || (depth >= MAX_DEPTH && count != 0)) {
            throw new ProtocolException("Menu model item count or nesting depth out of range");
        }
        budget[0] -= count;
        List<ContextMenuItem> items = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int command = reader.i32();
            String text = reader.string();
            int type = reader.i32();
            if (type < 0 || type >= ContextMenuItemType.values().length) throw new ProtocolException("Invalid menu item type");
            boolean enabled = flag(reader), checked = flag(reader), visible = flag(reader);
            List<ContextMenuItem> children = readItems(reader, depth + 1, budget);
            if (type != ContextMenuItemType.SUB_MENU.ordinal() && !children.isEmpty()) {
                throw new ProtocolException("Non-submenu item cannot contain child items");
            }
            items.add(ContextMenuItem.of(command, text, ContextMenuItemType.fromCode(type), enabled, checked, visible, children));
        }
        return List.copyOf(items);
    }

    private static boolean flag(BodyReader reader) {
        int value = reader.u8();
        if (value > 1) throw new ProtocolException("Invalid boolean field in menu model");
        return value == 1;
    }

    private static final class Entry {
        final Object owner;
        final Function<ContextMenuRequest, ? extends CompletionStage<MenuChoice>> requestHandler;
        final BiConsumer<ContextMenu, Consumer<MenuChoice>> legacyHandler;
        volatile boolean revoked;
        volatile CompletableFuture<Void> ready;
        Entry(Object owner, Function<ContextMenuRequest, ? extends CompletionStage<MenuChoice>> requestHandler,
                BiConsumer<ContextMenu, Consumer<MenuChoice>> legacyHandler) {
            this.owner = owner; this.requestHandler = requestHandler; this.legacyHandler = legacyHandler;
        }
    }
    private record State(Boolean applicationModel, Entry explicit, List<Entry> defaults,
                         long timeoutMillis, boolean versioned) {
        Entry selected() {
            if (explicit != null && !explicit.revoked) return explicit;
            for (int i = defaults.size() - 1; i >= 0; i--) if (!defaults.get(i).revoked) return defaults.get(i);
            return null;
        }
        boolean providesModel() {
            if (applicationModel != null) return applicationModel;
            Entry entry = selected();
            return entry != null && entry.requestHandler != null;
        }
    }
    private static final class Change {
        final UnaryOperator<State> update;
        final CompletableFuture<Void> result = new io.vlinx.webview.protocol.UiAwareFuture<>();
        Change(UnaryOperator<State> update) { this.update = update; }
    }
    private static final class Pending {
        final ContextMenu menu;
        final ContextMenuRequest request;
        final Entry entry;
        volatile CompletionStage<MenuChoice> stage;
        Pending(ContextMenu menu, ContextMenuRequest request, Entry entry) {
            this.menu = menu; this.request = request; this.entry = entry;
        }
        long generation() { return request == null ? 0 : request.targetGeneration(); }
    }
}
