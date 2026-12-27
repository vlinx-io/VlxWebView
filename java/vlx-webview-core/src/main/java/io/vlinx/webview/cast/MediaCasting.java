package io.vlinx.webview.cast;

import io.vlinx.webview.cast.event.CastEvent;
import io.vlinx.webview.protocol.BodyWriter;
import io.vlinx.webview.protocol.HostChannel;
import io.vlinx.webview.protocol.Message;
import io.vlinx.webview.protocol.MessageType;
import io.vlinx.webview.protocol.Results;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Entry point for media casting, obtained via {@code browser.mediaCasting()}. Corresponds to
 * JxBrowser's {@code MediaCasting}, unifying receiver discovery and cast session management.
 *
 * <pre>{@code
 * MediaCasting casting = browser.mediaCasting();
 * casting.refresh().join();
 * MediaReceiver tv = casting.await(r -> r.name().contains("Living Room"), Duration.ofSeconds(10));
 * CastSession session = casting.startPresentation(tv, MediaSource.defaultMediaReceiver()).join();
 * session.stop();
 * }</pre>
 *
 * <p><b>Supported capabilities in CEF:</b> CEF supports discovering receivers, launching Cast or
 * DIAL presentation applications (such as {@code cast:<appId>}), and terminating sessions. Tab
 * mirroring and desktop mirroring are not supported by CEF ({@code web_contents} is omitted when
 * creating routes and {@code libcef/browser/media_router/media_router_impl.cc} explicitly rejects
 * tab/desktop mirroring), so equivalents of JxBrowser's {@code Browser.cast()} and
 * {@code castScreen()} are not provided.
 */
public final class MediaCasting implements io.vlinx.webview.profile.ProfileService {

    /** Owning profile; see {@link io.vlinx.webview.profile.ProfileService}. */
    private volatile io.vlinx.webview.profile.Profile owningProfile;

    @Override
    public io.vlinx.webview.profile.Profile profile() {
        return owningProfile;
    }

    /** Associates this service with its owning profile. For internal use only. */
    public void profile(io.vlinx.webview.profile.Profile profile) {
        this.owningProfile = profile;
    }


    static final int OP_REFRESH = 0;
    static final int OP_LIST_SINKS = 1;
    static final int OP_CREATE_ROUTE = 2;
    static final int OP_TERMINATE = 3;
    static final int OP_LIST_ROUTES = 4;
    static final int OP_SUPPORTS = 5;

    private final HostChannel channel;
    private final Map<String, MediaReceiver> receivers = new LinkedHashMap<>();
    private final Map<String, CastSession> sessions = new LinkedHashMap<>();
    private final List<Consumer<CastEvent>> listeners = new CopyOnWriteArrayList<>();
    private final Object lock = new Object();

    public MediaCasting(HostChannel channel) {
        this.channel = channel;
    }

    /** Triggers receiver and route discovery (mDNS, DIAL) in the engine; discovered sinks arrive asynchronously. */
    public CompletableFuture<Void> refresh() {
        return request(OP_REFRESH, "", "").thenApply(r -> null);
    }

    /** Returns the currently known receivers. Call {@link #refresh()} first and allow a few seconds for discovery. */
    public List<MediaReceiver> list() {
        synchronized (lock) {
            return List.copyOf(receivers.values());
        }
    }

    /** Queries the engine's current receiver list asynchronously and updates the local cache. */
    public CompletableFuture<List<MediaReceiver>> listFromEngine() {
        return request(OP_LIST_SINKS, "", "").thenApply(response -> {
            adoptSinks(Results.records(response));
            return list();
        });
    }

    /** Waits up to 30 seconds for a receiver matching {@code condition} to be discovered. */
    public MediaReceiver await(Predicate<MediaReceiver> condition) {
        return await(condition, Duration.ofSeconds(30));
    }

    /**
     * Waits up to {@code timeout} for a receiver matching {@code condition} to be discovered.
     *
     * @throws java.util.concurrent.CompletionException wrapping {@link TimeoutException} if no
     *                                                  matching receiver appears before the timeout
     */
    public MediaReceiver await(Predicate<MediaReceiver> condition, Duration timeout) {
        refresh().join();
        long deadline = System.nanoTime() + timeout.toNanos();
        while (true) {
            for (MediaReceiver receiver : list()) {
                if (condition.test(receiver)) {
                    return receiver;
                }
            }
            if (System.nanoTime() > deadline) {
                throw new CompletionException(new TimeoutException(
                        "No matching media receiver found within " + timeout.toSeconds() + " seconds"));
            }
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new CompletionException(e);
            }
        }
    }

    /** Returns all currently active cast sessions. */
    public List<CastSession> castSessions() {
        synchronized (lock) {
            return sessions.values().stream().filter(CastSession::isAlive).toList();
        }
    }

    /**
     * Starts a presentation cast session to the specified receiver. Resolves to the active
     * {@link CastSession} on success, or fails with {@link CastSessionStartFailedException} (and
     * emits a {@code CastSessionStartFailed} event) on failure.
     */
    public CompletableFuture<CastSession> startPresentation(MediaReceiver receiver, MediaSource source) {
        return request(OP_CREATE_ROUTE, receiver.id(), source.url()).thenApply(response -> {
            List<Map<String, String>> records = Results.records(response);
            Map<String, String> record = records.isEmpty() ? Map.of() : records.get(0);
            ResultCode code = ResultCode.of(Integer.parseInt(record.getOrDefault("result", "0")));
            if (code != ResultCode.OK) {
                String error = record.getOrDefault("error", "");
                fire(new CastEvent.CastSessionStartFailed(code, error, CastMode.PRESENTATION));
                throw new CastSessionStartFailedException(
                        error.isEmpty() ? "Failed to start cast session: " + code : error, code);
            }
            String routeId = record.getOrDefault("routeId", "");
            synchronized (lock) {
                CastSession session = sessions.computeIfAbsent(routeId,
                        id -> new CastSession(this, id, receiver, source.url()));
                receiver.state(MediaReceiverState.CONNECTED);
                return session;
            }
        });
    }

    CompletableFuture<Boolean> supports(MediaReceiver receiver, MediaSource source) {
        return request(OP_SUPPORTS, receiver.id(), source.url()).thenApply(Results::bool);
    }

    CompletableFuture<Void> terminate(CastSession session) {
        return request(OP_TERMINATE, session.id(), "").thenApply(r -> null);
    }

    public void addListener(Consumer<CastEvent> listener) {
        listeners.add(listener);
    }

    public void removeListener(Consumer<CastEvent> listener) {
        listeners.remove(listener);
    }

    /** Dispatches cast events pushed from the native host. Invoked internally by {@code Browser}. */
    public void onEvent(Message message) {
        switch (message.type()) {
            case MessageType.CAST_SINKS -> adoptSinks(Results.recordsOf(message));
            case MessageType.CAST_ROUTES -> adoptRoutes(Results.recordsOf(message));
            case MessageType.CAST_ROUTE_STATE -> {
                var reader = message.reader();
                String routeId = reader.string();
                int state = reader.i32();
                // 2 = CLOSED, 3 = TERMINATED (matches cef_media_route_connection_state_t)
                if (state >= 2) {
                    CastSession session;
                    synchronized (lock) {
                        session = sessions.get(routeId);
                    }
                    if (session != null && session.isAlive()) {
                        session.alive(false);
                        if (session.mediaReceiver() != null) {
                            session.mediaReceiver().state(MediaReceiverState.AVAILABLE);
                        }
                        fire(new CastEvent.CastSessionStopped(session));
                    }
                }
            }
            default -> {
            }
        }
    }

    private void adoptSinks(List<Map<String, String>> records) {
        List<CastEvent> events = new ArrayList<>();
        synchronized (lock) {
            Map<String, MediaReceiver> fresh = new LinkedHashMap<>();
            for (Map<String, String> record : records) {
                String id = record.getOrDefault("id", "");
                MediaReceiver existing = receivers.get(id);
                if (existing == null) {
                    existing = new MediaReceiver(this, id, record.getOrDefault("name", ""),
                            MediaReceiver.IconType.of(Integer.parseInt(record.getOrDefault("icon", "7"))),
                            "1".equals(record.get("cast")), "1".equals(record.get("dial")));
                    events.add(new CastEvent.MediaReceiverDiscovered(existing));
                }
                fresh.put(id, existing);
            }
            for (MediaReceiver gone : receivers.values()) {
                if (!fresh.containsKey(gone.id())) {
                    gone.state(MediaReceiverState.UNAVAILABLE);
                    events.add(new CastEvent.MediaReceiverDisconnected(gone));
                }
            }
            receivers.clear();
            receivers.putAll(fresh);
        }
        events.forEach(this::fire);
    }

    private void adoptRoutes(List<Map<String, String>> records) {
        List<CastEvent> events = new ArrayList<>();
        synchronized (lock) {
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (Map<String, String> record : records) {
                String id = record.getOrDefault("id", "");
                seen.add(id);
                if (!sessions.containsKey(id)) {
                    MediaReceiver receiver = receivers.get(record.getOrDefault("sinkId", ""));
                    CastSession session = new CastSession(this, id, receiver, record.getOrDefault("sourceId", ""));
                    sessions.put(id, session);
                    if (receiver != null) {
                        receiver.state(MediaReceiverState.CONNECTED);
                    }
                    events.add(new CastEvent.CastSessionDiscovered(session));
                }
            }
            for (CastSession session : sessions.values()) {
                if (!seen.contains(session.id()) && session.isAlive()) {
                    session.alive(false);
                    if (session.mediaReceiver() != null) {
                        session.mediaReceiver().state(MediaReceiverState.AVAILABLE);
                    }
                    events.add(new CastEvent.CastSessionStopped(session));
                }
            }
        }
        events.forEach(this::fire);
    }

    private void fire(CastEvent event) {
        for (Consumer<CastEvent> listener : listeners) {
            try {
                listener.accept(event);
            } catch (RuntimeException e) {
                System.err.println("[vlx-webview] Cast event listener threw an exception: " + e);
            }
        }
    }

    private CompletableFuture<Message> request(int op, String a, String b) {
        byte[] body = new BodyWriter().u8(op).string(a).string(b).toBytes();
        return channel.send(MessageType.CAST_OP, body).thenApply(response -> {
            if (response.type() == MessageType.ERROR) {
                throw new CompletionException(
                        new IOException("Cast operation failed: " + response.reader().string()));
            }
            return response;
        });
    }
}
