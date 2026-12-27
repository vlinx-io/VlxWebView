package io.vlinx.webview.permission;

import io.vlinx.webview.callback.Advisable;
import io.vlinx.webview.callback.AsyncCallbackAction;
import io.vlinx.webview.callback.AsyncHandlers;
import io.vlinx.webview.callback.HandlerRegistration;
import io.vlinx.webview.frame.Frame;
import io.vlinx.webview.permission.callback.PermissionsCallback;
import io.vlinx.webview.permission.callback.RequestPermissionCallback;
import io.vlinx.webview.protocol.BodyWriter;
import io.vlinx.webview.protocol.HostChannel;
import io.vlinx.webview.protocol.Message;
import io.vlinx.webview.protocol.MessageType;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Manages web permission requests, obtained via {@code browser.permissions()} or {@code profile.permissions()}.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.permission.Permissions}.
 *
 * <pre>{@code
 * browser.permissions().set(RequestPermissionCallback.class, (params, tell) -> {
 *     if (params.permissionType() == PermissionType.GEOLOCATION) tell.grant();
 *     else tell.deny();
 * });
 * }</pre>
 *
 * <p>You can also install a whole-request handler via {@link #setHandler} or {@link #setAsyncHandler}
 * to inspect all requested permission types at once. Precedence order: explicit handler &gt;
 * {@link RequestPermissionCallback} &gt; default handler registered by a UI toolkit view.
 *
 * <h2>Default Behavior Without Any Handler</h2>
 *
 * <p>Falls back to the engine's built-in behavior. Under off-screen (Alloy-style) rendering, media access
 * requests are <b>denied</b> by default, while general permission prompts are <b>ignored</b> by default
 * (leaving the Promise on the page pending). Install a callback answering {@code deny()} if you want pages
 * to receive an explicit rejection.
 */
public final class Permissions implements AutoCloseable, Advisable<PermissionsCallback>, io.vlinx.webview.profile.ProfileService {

    /** The owning profile; see {@link io.vlinx.webview.profile.ProfileService}. */
    private volatile io.vlinx.webview.profile.Profile owningProfile;

    @Override
    public io.vlinx.webview.profile.Profile profile() {
        return owningProfile;
    }

    /** Sets the owning profile. <b>Internal use only.</b> */
    public void profile(io.vlinx.webview.profile.Profile profile) {
        this.owningProfile = profile;
    }


    private final HostChannel channel;
    private volatile PermissionHandler handler;
    private final AsyncHandlers<PermissionRequest, PermissionResponse> handlers;
    private final Map<Class<?>, PermissionsCallback> callbacks = new ConcurrentHashMap<>();
    /** Dedicated thread pool for running permission callbacks off the browser event thread. */
    private final ExecutorService callbackThreads = Executors.newCachedThreadPool(task -> {
        Thread thread = new Thread(task, "vlx-permission-callback");
        thread.setDaemon(true);
        return thread;
    });

    private volatile Function<String, Frame> frameResolver;
    private volatile Supplier<String> pageUrl = () -> "";

    /** Resolves a {@link Frame} by frame ID (an empty string denotes the main frame). <b>Internal use only</b>, wired by {@code Browser}. */
    public void frameResolver(Function<String, Frame> resolver) {
        this.frameResolver = resolver;
    }

    /** Supplies the current page URL. <b>Internal use only</b>, wired by {@code Browser}. */
    public void pageUrl(Supplier<String> url) {
        this.pageUrl = Objects.requireNonNull(url);
    }

    /** Notified when registered callbacks change (used by profile-level permissions to propagate callbacks to browsers). */
    private volatile Runnable changeListener;

    /**
     * Registers a listener invoked whenever callbacks change. <b>Internal use only</b>: used by
     * {@code Profile.permissions()} to mirror callbacks onto every browser belonging to the profile.
     */
    public void onCallbacksChanged(Runnable listener) {
        this.changeListener = listener;
    }

    /** Mirrors all callbacks from this instance onto {@code target}, adding present ones and removing absent ones. <b>Internal use only.</b> */
    public void copyCallbacksTo(Permissions target) {
        java.util.Set<Class<?>> classes = new java.util.HashSet<>(target.callbacks.keySet());
        classes.addAll(callbacks.keySet());
        for (Class<?> type : classes) {
            PermissionsCallback callback = callbacks.get(type);
            if (callback != null) {
                target.callbacks.put(type, callback);
            } else {
                target.callbacks.remove(type);
            }
        }
        target.callbacksChanged();
    }

    public Permissions(HostChannel channel) {
        this.channel = channel;
        this.handlers = new AsyncHandlers<>(enabled -> channel.send(MessageType.PERMISSION_CONFIG,
                new BodyWriter().u8(enabled ? 1 : 0).i32(PermissionResponse.ignore().code()).toBytes()).thenAccept(response -> {
                    if (response.type() == MessageType.ERROR) throw new CompletionException(
                            new IOException("Failed to configure host callback: " + response.reader().string()));
                }), PermissionResponse.deny());
    }

    @Override
    public <C extends PermissionsCallback> C set(Class<C> callbackClass, C callback) {
        Objects.requireNonNull(callbackClass, "callbackClass");
        Objects.requireNonNull(callback, "callback");
        C previous = callbackClass.cast(callbacks.put(callbackClass, callback));
        callbacksChanged();
        Runnable listener = changeListener;
        if (listener != null) listener.run();
        return previous;
    }

    @Override
    public <C extends PermissionsCallback> Optional<C> get(Class<C> callbackClass) {
        Objects.requireNonNull(callbackClass, "callbackClass");
        return Optional.ofNullable(callbackClass.cast(callbacks.get(callbackClass)));
    }

    @Override
    public <C extends PermissionsCallback> C remove(Class<C> callbackClass) {
        Objects.requireNonNull(callbackClass, "callbackClass");
        C removed = callbackClass.cast(callbacks.remove(callbackClass));
        callbacksChanged();
        Runnable listener = changeListener;
        if (listener != null) listener.run();
        return removed;
    }

    private void callbacksChanged() {
        handlers.setRouter(request -> {
            RequestPermissionCallback callback = get(RequestPermissionCallback.class).orElse(null);
            return callback == null ? null : r -> askPerType(callback, r);
        }, callbacks.containsKey(RequestPermissionCallback.class)).exceptionally(e -> {
            System.err.println("[vlx-webview] Failed to deliver permission callback configuration: " + e);
            return null;
        });
    }

    /** Queries the callback once per requested type: grants only if all succeed, and denies immediately upon any denial. */
    private CompletableFuture<PermissionResponse> askPerType(RequestPermissionCallback callback, PermissionRequest request) {
        CompletableFuture<PermissionResponse> answer = new io.vlinx.webview.protocol.UiAwareFuture<>();
        List<RequestPermissionCallback.Action> actions = new ArrayList<>();
        List<CompletableFuture<PermissionResponse>> parts = new ArrayList<>();
        for (PermissionType type : request.types()) {
            CompletableFuture<PermissionResponse> part = new io.vlinx.webview.protocol.UiAwareFuture<>();
            RequestPermissionCallback.Action action = new RequestPermissionCallback.Action(part::complete);
            actions.add(action);
            parts.add(part);
            part.thenAccept(response -> {
                if (response.code() != PermissionResponse.grant().code()) answer.complete(PermissionResponse.deny());
            });
            RequestPermissionCallback.Params params = new RequestPermissionCallback.Params() {
                public Frame frame() { return request.frame(); }
                public String url() { return pageUrl.get(); }
                public PermissionType permissionType() { return type; }
                @Override public String toString() { return "Params[" + type + " " + request.origin() + "]"; }
            };
            callbackThreads.execute(() -> {
                try {
                    callback.on(params, action);
                } catch (Throwable error) {
                    if (!action.isClosed()) action.deny();
                }
            });
        }
        // Completion stage ordering is not guaranteed, so verify every part explicitly when all complete.
        CompletableFuture.allOf(parts.toArray(CompletableFuture[]::new)).thenRun(() -> answer.complete(
                parts.stream().allMatch(part -> part.join().code() == PermissionResponse.grant().code())
                        ? PermissionResponse.grant() : PermissionResponse.deny()));
        answer.whenComplete((value, error) -> actions.forEach(a -> AsyncCallbackAction.invalidate(a)));
        return answer;
    }

    /**
     * Installs a handler receiving the entire request at once. <b>Replaces any previous handler</b>;
     * pass {@code null} to remove. Takes precedence over {@link RequestPermissionCallback}.
     */
    public CompletableFuture<Void> setHandler(PermissionHandler handler) {
        this.handler = handler;
        return handlers.setHandler(handler == null ? null : request ->
                CompletableFuture.completedFuture(handler.onRequest(request)));
    }

    /** Installs an asynchronous handler; must schedule work asynchronously without blocking the Browser event thread on UI results. */
    public CompletableFuture<Void> setAsyncHandler(Function<PermissionRequest, ? extends CompletionStage<PermissionResponse>> handler) {
        this.handler = null;
        return handlers.setHandler(handler);
    }

    /** Registers a fallback handler; explicit application handlers take precedence, and closing the registration cancels pending requests and restores the prior fallback. */
    public HandlerRegistration registerDefaultHandler(Object owner,
            Function<PermissionRequest, ? extends CompletionStage<PermissionResponse>> handler) {
        return handlers.register(owner, handler);
    }

    public void setHandlerTimeout(Duration timeout) { handlers.setTimeout(timeout); }
    public void invalidateRequest(long id) { handlers.invalidate(id); }

    @Override
    public void close() {
        handlers.close();
        callbackThreads.shutdown();
    }

    public PermissionHandler handler() {
        return handler;
    }

    /** Dispatches an incoming permission request from the host. Invoked internally by {@code Browser}. */
    public void onEvent(Message message) {
        var reader = message.reader();
        long id = reader.i64();
        boolean mediaAccess = reader.u8() == 0;
        String origin = reader.string();
        int mask = reader.i32();
        String frameId = reader.string();
        boolean mainFrame = reader.u8() != 0;
        PermissionRequest request = PermissionRequest.fromEngine(id, origin, mask, mediaAccess,
                frameId.isEmpty() || frameResolver == null ? null : frameResolver.apply(mainFrame ? "" : frameId));

        handlers.dispatch(id, request, response -> {
            byte[] body = new BodyWriter()
                    .i64(id)
                    .i32(response.code())
                    .i32(response.allowedMask(request))
                    .toBytes();
            channel.send(MessageType.PERMISSION_RESULT, body).exceptionally(e -> {
                System.err.println("[vlx-webview] Failed to deliver permission response: " + e);
                return null;
            });
        });
    }
}
