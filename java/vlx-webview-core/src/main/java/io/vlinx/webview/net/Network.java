package io.vlinx.webview.net;

import io.vlinx.webview.protocol.BodyReader;
import io.vlinx.webview.protocol.BodyWriter;
import io.vlinx.webview.protocol.Message;
import io.vlinx.webview.protocol.MessageType;

import java.io.IOException;
import io.vlinx.webview.callback.AsyncHandlers;
import io.vlinx.webview.callback.HandlerRegistration;
import java.time.Duration;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Entry point for browser networking features, obtained via {@code browser.network()}.
 *
 * <p>Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.net.Network}.
 *
 * <h2>Explicit Event Subscription</h2>
 *
 * <p>No network events are pushed by default. Because a complex page can issue hundreds of requests
 * with multiple lifecycle stages each, forwarding every event across the process boundary
 * unconditionally would be wasteful. Declare which event kinds to observe first:
 *
 * <pre>{@code
 * network.observe(NetEventKind.REQUEST_STARTED, NetEventKind.COMPLETED).join();
 * network.addObserver(event -> {
 *     if (event instanceof NetEvent.RequestStarted started) {
 *         System.out.println(started.request().url());
 *     }
 * });
 * }</pre>
 *
 * <p>Response body chunks are even more expensive and are subscribed separately by URL pattern;
 * see {@link #observeBody(String...)}.
 *
 * <h2>Observer Threading</h2>
 *
 * <p>Like other browser events, observers run on the instance's event thread. <b>Avoid blocking or
 * slow operations inside observers</b>, as that thread is responsible for dispatching events and
 * completing request futures.
 */
public final class Network implements io.vlinx.webview.callback.Advisable<io.vlinx.webview.net.callback.NetworkCallback>,
        io.vlinx.webview.event.Observable<io.vlinx.webview.net.event.NetworkEvent>, io.vlinx.webview.profile.ProfileService {

    /** Owning profile; see {@link io.vlinx.webview.profile.ProfileService}. */
    private volatile io.vlinx.webview.profile.Profile owningProfile;

    @Override
    public io.vlinx.webview.profile.Profile profile() {
        return owningProfile;
    }

    /** Sets the owning profile. <b>Internal use only</b>. */
    public void profile(io.vlinx.webview.profile.Profile profile) {
        this.owningProfile = profile;
        cookies.profile(profile);
        proxy.profile(profile);
    }


    private final NetTransport transport;
    private final CookieStore cookies;
    private final List<Consumer<NetEvent>> observers = new CopyOnWriteArrayList<>();

    /** Currently subscribed event kinds; together with the fields below, forms the full host configuration. */
    private final Set<NetEventKind> kinds = EnumSet.noneOf(NetEventKind.class);
    private List<String> bodyPatterns = List.of();
    private List<String> interceptPatterns = List.of();
    private List<ResponseReplaceRule> replaceRules = List.of();
    private List<String> rewritePatterns = List.of();
    private volatile ResponseRewriter responseRewriter;
    private volatile NetInterceptor interceptor;
    private volatile Executor interceptExecutor;
    private volatile AuthHandler authHandler;
    private volatile boolean authConfigured;
    private final AsyncHandlers<AuthChallenge, AuthCredentials> authHandlers;
    private volatile CertificateHandler certificateHandler;
    private volatile ClientCertificateHandler clientCertificateHandler;
    /** Whether CertificateErrorCallback / SelectClientCertificateCallback are registered on the Browser. */
    private volatile boolean certificateCallback;
    private volatile boolean clientCertificateCallback;
    private final HttpAuthPreferences httpAuthPreferences = new HttpAuthPreferences(this);
    private volatile Supplier<CompletableFuture<Object>> userAgentSource;

    public Network(NetTransport transport) {
        this.transport = transport;
        this.cookies = new CookieStore(transport);
        this.authHandlers = new AsyncHandlers<>(enabled -> {
            authConfigured = enabled;
            return pushConfig();
        }, null);
    }

    /**
     * Configures how {@code Network} retrieves the active user-agent string. <b>Internal use only</b>;
     * called by {@code Browser} after initialization. Because CEF has no direct user-agent query API,
     * this reads {@code navigator.userAgent} from the page.
     */
    public void userAgentSource(Supplier<CompletableFuture<Object>> source) {
        this.userAgentSource = source;
    }

    // ---------------------------------------------------------------- JxBrowser-style callbacks

    private final java.util.Map<Class<?>, io.vlinx.webview.net.callback.NetworkCallback> callbacks =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** Dedicated executor for callbacks so the event thread is not blocked. */
    private final java.util.concurrent.ExecutorService callbackThreads = java.util.concurrent.Executors.newCachedThreadPool(task -> {
        Thread thread = new Thread(task, "vlx-network-callback");
        thread.setDaemon(true);
        return thread;
    });
    private volatile io.vlinx.webview.Browser browser;

    /** Sets the owning browser of this {@code Network}. <b>Internal use only</b>; called by {@code Browser} after creation. */
    public void owner(io.vlinx.webview.Browser browser) {
        this.browser = browser;
    }

    @Override
    public <C extends io.vlinx.webview.net.callback.NetworkCallback> C set(Class<C> callbackClass, C callback) {
        Objects.requireNonNull(callbackClass, "callbackClass");
        Objects.requireNonNull(callback, "callback");
        C previous = callbackClass.cast(callbacks.put(callbackClass, callback));
        callbacksChanged();
        Runnable listener = callbacksListener;
        if (listener != null) listener.run();
        return previous;
    }

    @Override
    public <C extends io.vlinx.webview.net.callback.NetworkCallback> java.util.Optional<C> get(Class<C> callbackClass) {
        Objects.requireNonNull(callbackClass, "callbackClass");
        return java.util.Optional.ofNullable(callbackClass.cast(callbacks.get(callbackClass)));
    }

    @Override
    public <C extends io.vlinx.webview.net.callback.NetworkCallback> C remove(Class<C> callbackClass) {
        Objects.requireNonNull(callbackClass, "callbackClass");
        C removed = callbackClass.cast(callbacks.remove(callbackClass));
        callbacksChanged();
        Runnable listener = callbacksListener;
        if (listener != null) listener.run();
        return removed;
    }

    // ---------------------------------------------------------------- Profile-level (Profile.network())

    private volatile Runnable callbacksListener;
    private volatile java.util.function.Consumer<Class<? extends io.vlinx.webview.net.event.NetworkEvent>> subscribeListener;
    private final java.util.Set<Class<? extends io.vlinx.webview.net.event.NetworkEvent>> subscribedClasses =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Invoked whenever callbacks change. <b>Internal use only</b>: profile-level network propagates callbacks to each browser in the profile. */
    public void onCallbacksChanged(Runnable listener) {
        this.callbacksListener = listener;
    }

    /** Invoked when a new network event class is subscribed. <b>Internal use only</b>: profile-level network subscribes and forwards from each browser in the profile. */
    public void onEventSubscribed(java.util.function.Consumer<Class<? extends io.vlinx.webview.net.event.NetworkEvent>> listener) {
        this.subscribeListener = listener;
    }

    /** Returns the set of subscribed event classes. <b>Internal use only</b>. */
    public java.util.Set<Class<? extends io.vlinx.webview.net.event.NetworkEvent>> subscribedEventClasses() {
        return java.util.Set.copyOf(subscribedClasses);
    }

    /** Mirrors callbacks from this instance onto {@code target}, setting present callbacks and removing absent ones. <b>Internal use only</b>. */
    public void copyCallbacksTo(Network target) {
        java.util.Set<Class<?>> classes = new java.util.HashSet<>(target.callbacks.keySet());
        classes.addAll(callbacks.keySet());
        for (Class<?> type : classes) {
            io.vlinx.webview.net.callback.NetworkCallback callback = callbacks.get(type);
            if (callback != null) {
                target.callbacks.put(type, callback);
            } else {
                target.callbacks.remove(type);
            }
        }
        target.callbacksChanged();
    }

    /** Forwards events of {@code eventClass} from {@code source} to this instance's subscribers. <b>Internal use only</b>. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public void forwardFrom(Network source, Class<? extends io.vlinx.webview.net.event.NetworkEvent> eventClass) {
        source.on((Class) eventClass, event -> typedSubscriptions.dispatch((io.vlinx.webview.net.event.NetworkEvent) event));
    }

    private void callbacksChanged() {
        boolean cookieGet = callbacks.containsKey(io.vlinx.webview.net.callback.CanGetCookiesCallback.class);
        boolean cookieSet = callbacks.containsKey(io.vlinx.webview.net.callback.CanSetCookieCallback.class);
        transport.send(MessageType.NET_COOKIE_FILTER_CONFIG, new BodyWriter().u8(cookieGet ? 1 : 0).u8(cookieSet ? 1 : 0).toBytes())
                .exceptionally(e -> {
                    System.err.println("[vlx-webview] Failed to send cookie filter configuration: " + e);
                    return null;
                });
        boolean wanted = callbacks.containsKey(io.vlinx.webview.net.callback.BeforeUrlRequestCallback.class)
                || callbacks.containsKey(io.vlinx.webview.net.callback.BeforeStartTransactionCallback.class)
                || callbacks.containsKey(io.vlinx.webview.net.callback.BeforeSendUploadDataCallback.class);
        if (wanted != requestCallbacks) {
            requestCallbacks = wanted;
            pushConfig().exceptionally(e -> {
                System.err.println("[vlx-webview] Failed to send request callback configuration: " + e);
                return null;
            });
        }
        authHandlers.setRouter(request -> {
            var callback = get(io.vlinx.webview.net.callback.AuthenticateCallback.class).orElse(null);
            return callback == null ? null : challenge -> askAuthenticate(callback, challenge);
        }, callbacks.containsKey(io.vlinx.webview.net.callback.AuthenticateCallback.class)).exceptionally(e -> {
            System.err.println("[vlx-webview] Failed to send authentication callback configuration: " + e);
            return null;
        });
    }

    /** Invokes {@code AuthenticateCallback} on a callback thread; cancels if it throws before answering. */
    private CompletableFuture<AuthCredentials> askAuthenticate(io.vlinx.webview.net.callback.AuthenticateCallback callback,
                                                               AuthChallenge challenge) {
        CompletableFuture<AuthCredentials> answer = new io.vlinx.webview.protocol.UiAwareFuture<>();
        var action = new io.vlinx.webview.net.callback.AuthenticateCallback.Action(answer::complete);
        answer.whenComplete((value, error) -> io.vlinx.webview.callback.AsyncCallbackAction.invalidate(action));
        io.vlinx.webview.Browser owner = browser;
        var params = new io.vlinx.webview.net.callback.AuthenticateCallback.Params() {
            public String url() { return challenge.originUrl(); }
            public String scheme() { return challenge.scheme().toLowerCase(java.util.Locale.ROOT); }
            public HostPort hostPort() { return HostPortValue.of(challenge.host(), challenge.port()); }
            public boolean isProxy() { return challenge.proxy(); }
            public java.util.Optional<io.vlinx.webview.Browser> browser() {
                return owner != null && owner.isAlive() ? java.util.Optional.of(owner) : java.util.Optional.empty();
            }
            @Override public String toString() { return "Params[" + challenge + "]"; }
        };
        callbackThreads.execute(() -> {
            try {
                callback.on(params, action);
            } catch (Throwable error) {
                if (!action.isClosed()) action.cancel();
            }
        });
        return answer;
    }

    /** Returns the HTTP integrated authentication (NTLM, Negotiate) allowlist preferences. */
    public HttpAuthPreferences httpAuthPreferences() {
        return httpAuthPreferences;
    }

    /**
     * Returns the current {@code Accept-Language} header value (for example,
     * {@code en-US,en;q=0.9}). Synchronous, matching JxBrowser's {@code Network.acceptLanguage()};
     * use {@link #acceptLanguageAsync()} to avoid blocking.
     */
    public String acceptLanguage() {
        return awaitNet(acceptLanguageAsync(), "Accept-Language");
    }

    public CompletableFuture<String> acceptLanguageAsync() {
        return preference("intl.accept_languages");
    }

    /**
     * Updates {@code Accept-Language}. {@code navigator.languages} updates immediately in the page;
     * HTTP request headers use the new value starting from the <b>next navigation</b> (subresource
     * {@code fetch} calls from an already loaded document retain the language list fixed at
     * navigation time).
     *
     * <p>If {@code EngineOptions.acceptLanguages} was specified at startup, the engine uses that
     * startup setting for request headers regardless of runtime preference changes here.
     *
     * @param languages comma-separated language list, such as {@code de-DE,de,en}
     */
    public void acceptLanguage(String languages) {
        awaitNet(acceptLanguageAsync(languages), "setting Accept-Language");
    }

    public CompletableFuture<Void> acceptLanguageAsync(String languages) {
        return preference("intl.accept_languages", languages);
    }

    /**
     * Returns the active user-agent string, corresponding to JxBrowser's {@code Network.userAgent()}.
     *
     * <p>Because CEF has no direct user-agent query API, this value is read from
     * {@code navigator.userAgent} once the browser instance and its main frame are initialized.
     */
    public String userAgent() {
        return awaitNet(userAgentAsync(), "user agent");
    }

    public CompletableFuture<String> userAgentAsync() {
        Supplier<CompletableFuture<Object>> source = userAgentSource;
        if (source == null) {
            return CompletableFuture.failedFuture(
                    new IllegalStateException("Browser instance is not ready; cannot retrieve user agent"));
        }
        return source.get().thenApply(String::valueOf);
    }

    /** Blocks synchronously for a network operation result; disallowed on the control channel reader or event thread. <b>Internal use only</b>. */
    <T> T awaitNet(CompletableFuture<T> future, String what) {
        io.vlinx.webview.Browser owner = browser;
        if (owner != null && owner.mustNotBlockHere()) {
            throw new IllegalStateException("Cannot block synchronously for " + what + " on the control channel reader or event thread; use the async method instead");
        }
        if (owner != null && !owner.isAlive()) throw new io.vlinx.webview.ObjectClosedException("Browser is already closed");
        try {
            return future.get(30, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for " + what, e);
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable cause = e.getCause() instanceof CompletionException c && c.getCause() != null ? c.getCause() : e.getCause();
            if (cause instanceof RuntimeException runtime) throw runtime;
            throw new IllegalStateException("Failed to complete " + what + ": " + cause.getMessage(), cause);
        } catch (java.util.concurrent.TimeoutException e) {
            throw new IllegalStateException("Timed out waiting for " + what, e);
        }
    }

    /** Waits synchronously using the same thread-safety rules as synchronous methods on this class. <b>Internal use only</b>; used by {@code BrowserSettings}. */
    public <T> T awaitInternal(CompletableFuture<T> future, String what) {
        return awaitNet(future, what);
    }

    /** Reads a string-valued Chromium preference. <b>Internal use only</b>; used by settings on {@code Browser}. */
    public CompletableFuture<String> preferenceValue(String name) {
        return preference(name);
    }

    /** Writes a string-valued Chromium preference. <b>Internal use only</b>. */
    public CompletableFuture<Void> preferenceValue(String name, String value) {
        return preference(name, value);
    }

    /** Reads a string-valued Chromium preference via {@code BROWSER_OP} opcode 6, returning an empty string if unset. */
    CompletableFuture<String> preference(String name) {
        byte[] body = new BodyWriter().i32(6).string(name).toBytes();
        return request(MessageType.BROWSER_OP, body, "reading preference " + name).thenApply(response -> {
            var reader = response.reader();
            int count = reader.i32();
            return count > 0 ? reader.string() : "";
        });
    }

    /** Writes a string-valued Chromium preference via {@code BROWSER_OP} opcode 7. */
    CompletableFuture<Void> preference(String name, String value) {
        byte[] body = new BodyWriter().i32(7).string(name + "\n" + value).toBytes();
        return request(MessageType.BROWSER_OP, body, "writing preference " + name).thenApply(response -> null);
    }

    private CompletableFuture<Message> request(int type, byte[] body, String what) {
        return transport.send(type, body).thenApply(response -> {
            if (response.type() == MessageType.ERROR) {
                throw new CompletionException(
                        new IOException("Failed while " + what + ": " + response.reader().string()));
            }
            return response;
        });
    }

    /** Returns the cookie store for reading, writing, and deleting cookies. */
    public CookieStore cookies() {
        return cookies;
    }

    /**
     * Declares which event kinds to observe. <b>Replaces the entire subscription</b> rather than
     * appending--a second call overwrites the first.
     *
     * <p>Calling with no arguments unsubscribes from all event kinds.
     */
    public CompletableFuture<Void> observe(NetEventKind... wanted) {
        synchronized (this) {
            kinds.clear();
            kinds.addAll(Arrays.asList(wanted));
        }
        return pushConfig();
    }

    /**
     * Declares URL patterns whose response body chunks should be streamed to Java. <b>Replaces the
     * entire pattern list</b>.
     *
     * <p>Patterns support {@code *} as the sole wildcard, e.g., {@code "*.png"} or
     * {@code "http://127.0.0.1:*\/api/*"}. Passing {@code "*"} forwards every byte of every
     * resource across the process boundary and should only be used for diagnostics.
     *
     * <p>Calling with no arguments unsubscribes from all response bodies.
     */
    public CompletableFuture<Void> observeBody(String... urlPatterns) {
        synchronized (this) {
            bodyPatterns = List.of(urlPatterns);
        }
        return pushConfig();
    }

    // ---------------------------------------------------------------- Scheme callbacks (EngineOptions.addScheme)

    private volatile Map<String, io.vlinx.webview.net.callback.InterceptUrlRequestCallback> schemeCallbacks = Map.of();

    /**
     * Installs scheme callbacks from {@code EngineOptions.schemes()}. <b>Internal use only</b>;
     * called by {@code Browser} at startup. {@code http}/{@code https} callbacks run through request
     * interception, while custom schemes run through {@link #onSchemeRequest}.
     */
    public CompletableFuture<Void> useSchemeCallbacks(
            Map<Scheme, io.vlinx.webview.net.callback.InterceptUrlRequestCallback> callbacks) {
        Map<String, io.vlinx.webview.net.callback.InterceptUrlRequestCallback> byName = new LinkedHashMap<>();
        callbacks.forEach((scheme, callback) -> byName.put(scheme.name(), callback));
        schemeCallbacks = java.util.Collections.unmodifiableMap(byName);
        return byName.containsKey("http") || byName.containsKey("https") ? pushConfig() : CompletableFuture.completedFuture(null);
    }

    /** Returns whether a scheme callback is registered for the given custom scheme. <b>Internal use only</b>. */
    public boolean handlesScheme(String scheme) {
        return schemeCallbacks.containsKey(scheme);
    }

    /**
     * Dispatches a custom scheme request ({@code SCHEME_REQUEST}) to its registered scheme callback
     * on a callback thread and sends the response back to the host. <b>Internal use only</b>; called
     * by {@code Browser} when {@link #handlesScheme} is {@code true}. Answering {@code proceed}
     * results in a 404 response to the page.
     */
    public void onSchemeRequest(Message message) {
        var reader = message.reader();
        long requestId = reader.i64();
        String scheme = reader.string();
        String url = reader.string();
        String method = reader.string();
        int count = reader.i32();
        List<HttpHeader> headers = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String name = reader.string();
            headers.add(HttpHeader.of(name, reader.string()));
        }
        byte[] body = reader.bytes();
        long engineId = reader.remaining() >= 12 ? reader.i64() : requestId;
        ResourceType type = reader.remaining() >= 4 ? ResourceType.fromCode(reader.i32()) : ResourceType.fromCode(0);
        var callback = schemeCallbacks.get(scheme);
        UrlRequest urlRequest = new UrlRequestValue(engineId, url, method, type, 0, 0, browser);
        callbackThreads.execute(() -> {
            UrlRequestJobImpl job = callback == null ? null : askScheme(callback, urlRequest, body, List.copyOf(headers));
            BodyWriter writer = new BodyWriter().i64(requestId);
            if (job == null) {
                writer.u8(0).i32(404).string("text/plain").i32(0).bytes(new byte[0]).i64(0);
            } else {
                writer.u8(1).i32(job.options.httpStatus().value()).string(job.mimeType());
                writeHeaders(writer, job);
                writer.bytes(new byte[0]).i64(job.streamId);
            }
            sendChecked(MessageType.SCHEME_RESPONSE, writer.toBytes(), "custom scheme response");
            if (job != null) job.attach((kind, bytes) -> sendChecked(kind, bytes, "response body chunk"));
        });
    }

    /** Invokes the scheme callback on the current thread. Returns the intercepted job, or {@code null} on {@code proceed}, {@code null}, or exception. */
    private UrlRequestJobImpl askScheme(io.vlinx.webview.net.callback.InterceptUrlRequestCallback callback,
                                        UrlRequest urlRequest, byte[] upload, List<HttpHeader> headers) {
        List<UrlRequestJobImpl> created = new java.util.concurrent.CopyOnWriteArrayList<>();
        Optional<UploadData> uploadData = upload.length == 0 ? Optional.empty()
                : Optional.of(typedUploadData(upload, headerValue(headers, "Content-Type")));
        var params = new io.vlinx.webview.net.callback.InterceptUrlRequestCallback.Params() {
            public UrlRequest urlRequest() { return urlRequest; }
            public Optional<UploadData> uploadData() { return uploadData; }
            public List<HttpHeader> httpHeaders() { return headers; }
            public UrlRequestJob newUrlRequestJob(UrlRequestJob.Options options) {
                UrlRequestJobImpl job = new UrlRequestJobImpl(java.util.Objects.requireNonNull(options, "options"));
                created.add(job);
                return job;
            }
        };
        io.vlinx.webview.net.callback.InterceptUrlRequestCallback.Response response = null;
        try {
            response = callback.on(params);
        } catch (Throwable error) {
            System.err.println("[vlx-webview] InterceptUrlRequestCallback threw an exception; proceeding: " + urlRequest.url() + ", " + error);
        }
        UrlRequestJobImpl chosen = response == null ? null : response.job()
                .filter(job -> job instanceof UrlRequestJobImpl impl && created.contains(impl))
                .map(job -> (UrlRequestJobImpl) job).orElse(null);
        for (UrlRequestJobImpl job : created) if (job != chosen) job.discard();
        return chosen;
    }

    /** Replies to an {@code http}/{@code https} interception point with a streaming {@code UrlRequestJob}: headers are sent first, followed by body chunks. */
    private void replyJob(long interceptId, UrlRequestJobImpl job) {
        BodyWriter writer = new BodyWriter().i64(interceptId).u8(2).u8(0)
                .i32(job.options.httpStatus().value()).string("").string(job.mimeType()).string(job.charset());
        writeHeaders(writer, job);
        writer.bytes(new byte[0]).i64(job.streamId);
        sendChecked(MessageType.NET_DECISION, writer.toBytes(), "interception decision");
        job.attach((kind, bytes) -> sendChecked(kind, bytes, "response body chunk"));
    }

    private static void writeHeaders(BodyWriter writer, UrlRequestJobImpl job) {
        List<HttpHeader> headers = job.options.httpHeaders();
        writer.i32(headers.size());
        for (HttpHeader header : headers) writer.string(header.name()).string(header.value());
    }

    /** Sends a message and logs any host {@code ERROR} or transport failure so stalled requests do not fail silently. */
    private void sendChecked(int type, byte[] body, String what) {
        transport.send(type, body).thenAccept(response -> {
            if (response.type() == MessageType.ERROR) {
                System.err.println("[vlx-webview] Host rejected " + what + ": " + response.reader().string());
            }
        }).exceptionally(error -> {
            System.err.println("[vlx-webview] Failed to send " + what + ": " + error);
            return null;
        });
    }

    private UrlRequest urlRequestOf(NetRequest request) {
        return new UrlRequestValue(request.id(), request.url(), request.method(), request.resourceType(), 0, 0, browser);
    }

    private static List<HttpHeader> headersOf(Map<String, List<String>> headers) {
        List<HttpHeader> list = new ArrayList<>();
        headers.forEach((name, values) -> values.forEach(value -> list.add(HttpHeader.of(name, value))));
        return List.copyOf(list);
    }

    private static String schemeOf(String url) {
        int colon = url.indexOf(':');
        return colon <= 0 ? "" : url.substring(0, colon).toLowerCase(java.util.Locale.ROOT);
    }

    // ---------------------------------------------------------------- Interception

    /**
     * Installs a request interceptor invoked before each matching request is sent.
     *
     * <p><b>Replaces the entire interceptor configuration</b>--a second call overwrites the first.
     * Omitting URL patterns disables interception.
     *
     * <p>Patterns support {@code *} as the sole wildcard. Passing {@code "*"} intercepts every
     * request across the process boundary and should only be used when necessary.
     *
     * <p>Runs on the browser instance's event thread. Use {@link #intercept(NetInterceptor, Executor, String...)}
     * for slow or blocking work.
     */
    public CompletableFuture<Void> intercept(NetInterceptor interceptor, String... urlPatterns) {
        return intercept(interceptor, null, urlPatterns);
    }

    /**
     * Installs a request interceptor running on the supplied {@code executor}.
     *
     * <p>Because CEF suspends intercepted requests asynchronously without blocking native threads,
     * the interceptor may perform database queries or file I/O without stalling the host process
     * (only holding up the intercepted resource itself).
     */
    public CompletableFuture<Void> intercept(NetInterceptor interceptor,
                                             Executor executor,
                                             String... urlPatterns) {
        this.interceptor = interceptor;
        this.interceptExecutor = executor;
        synchronized (this) {
            interceptPatterns = List.of(urlPatterns);
        }
        return pushConfig();
    }

    /** Removes the request interceptor. */
    public CompletableFuture<Void> stopIntercepting() {
        return intercept(null);
    }

    // ---------------------------------------------------------------- Response body rewriting

    /**
     * Installs declarative response body replacement rules. <b>Replaces the entire rule set</b>;
     * calling with no arguments clears all rules.
     *
     * <p>Executed natively as a stream inside the host process--<b>zero response bytes enter the
     * Java process</b>--making it inexpensive regardless of payload size. Matches spanning chunk
     * boundaries are handled transparently.
     *
     * <pre>{@code
     * network.replaceInResponses(
     *         ResponseReplaceRule.text("*\/text*", "ORIGINAL-TEXT", "REPLACED-TEXT")).join();
     * }</pre>
     */
    public CompletableFuture<Void> replaceInResponses(ResponseReplaceRule... rules) {
        synchronized (this) {
            replaceRules = List.of(rules);
        }
        return pushConfig();
    }

    /**
     * Installs a full-response rewriter: for matching requests, the original status code, headers,
     * and body are delivered to {@code rewriter} before reaching the page. <b>Replaces the entire
     * rewriter configuration</b>; omitting URL patterns disables rewriting.
     *
     * <p>Unlike {@link #replaceInResponses}, this buffers the full response body in memory and
     * transfers it across the process boundary. Use it when replacement logic depends on inspecting
     * the response dynamically; prefer {@link #replaceInResponses} for static byte/text substitutions.
     */
    public CompletableFuture<Void> rewriteResponses(ResponseRewriter rewriter,
                                                    String... urlPatterns) {
        this.responseRewriter = rewriter;
        synchronized (this) {
            rewritePatterns = List.of(urlPatterns);
        }
        return pushConfig();
    }

    // ---------------------------------------------------------------- Proxy, authentication, and certificates

    /**
     * Applies a proxy configuration to the browser instance. Takes effect immediately without
     * reloading the page.
     *
     * <p>Note that Chromium bypasses proxies for loopback addresses by default. Include
     * {@code <-loopback>} in the bypass list if {@code 127.0.0.1} should also use the proxy;
     * see {@link ProxyConfig}.
     */
    public CompletableFuture<Void> setProxy(ProxyConfig config) {
        byte[] body = new BodyWriter()
                .i32(config.mode())
                .string(config.rules())
                .string(config.bypassList())
                .string(config.pacUrl())
                .toBytes();
        return transport.send(MessageType.NET_PROXY, body).thenAccept(Network::requireOk)
                .thenRun(() -> currentProxy = config);
    }

    /** Most recently applied proxy configuration; defaults to system proxy settings. */
    private volatile ProxyConfig currentProxy = io.vlinx.webview.net.proxy.SystemProxyConfig.newInstance();
    private final io.vlinx.webview.net.proxy.Proxy proxy = new io.vlinx.webview.net.proxy.Proxy(this);

    /** Returns the JxBrowser-compatible proxy service. */
    public io.vlinx.webview.net.proxy.Proxy proxy() {
        return proxy;
    }

    /** Returns the most recently applied proxy configuration. <b>Internal use only</b>. */
    public ProxyConfig currentProxy() {
        return currentProxy;
    }

    /**
     * Installs an HTTP/proxy authentication handler queried when a server or proxy requests credentials.
     *
     * <p>When unset, CEF's default behavior applies (canceling authentication and surfacing a 401/407 response).
     */
    public CompletableFuture<Void> setAuthHandler(AuthHandler handler) {
        this.authHandler = handler;
        return authHandlers.setHandler(handler == null ? null : challenge ->
                CompletableFuture.completedFuture(handler.authenticate(challenge)));
    }

    public CompletableFuture<Void> setAsyncAuthHandler(
            Function<AuthChallenge, ? extends CompletionStage<AuthCredentials>> handler) {
        authHandler = null;
        return authHandlers.setHandler(handler);
    }

    public HandlerRegistration registerDefaultAuthHandler(Object owner,
            Function<AuthChallenge, ? extends CompletionStage<AuthCredentials>> handler) {
        return authHandlers.register(owner, handler);
    }

    public void setAuthHandlerTimeout(Duration timeout) { authHandlers.setTimeout(timeout); }
    public void invalidateAuthRequest(long id) { authHandlers.invalidate(id); }
    public void closeCallbacks() {
        authHandlers.close();
        callbackThreads.shutdown();
    }

    /**
     * Installs a TLS certificate error handler queried when server certificate validation fails.
     *
     * <p>When unset, invalid certificates are rejected by default and the browser displays a
     * certificate error page.
     */
    public CompletableFuture<Void> setCertificateHandler(CertificateHandler handler) {
        this.certificateHandler = handler;
        return pushConfig();
    }

    /** Installs a client certificate handler queried when a server requests TLS client authentication. */
    public CompletableFuture<Void> setClientCertificateHandler(ClientCertificateHandler handler) {
        this.clientCertificateHandler = handler;
        return pushConfig();
    }

    /**
     * Notifies {@code Network} that TLS callbacks on {@code Browser} were added or removed.
     * <b>Internal use only</b>; called by {@code Browser}. Certificate errors and client certificate
     * prompts use CEF's default behavior unless a handler or callback is registered.
     */
    public void tlsCallbacksChanged(boolean certificate, boolean clientCertificate) {
        if (certificate == certificateCallback && clientCertificate == clientCertificateCallback) return;
        certificateCallback = certificate;
        clientCertificateCallback = clientCertificate;
        pushConfig().exceptionally(e -> {
            System.err.println("[vlx-webview] Failed to send certificate callback configuration: " + e);
            return null;
        });
    }

    /** Registers a network event observer. Call {@link #observe} first to subscribe to the desired event kinds. */
    public void addObserver(Consumer<NetEvent> observer) {
        observers.add(observer);
    }

    public void removeObserver(Consumer<NetEvent> observer) {
        observers.remove(observer);
    }

    private CompletableFuture<Void> pushConfig() {
        int mask;
        List<String> bodies;
        List<String> intercepts;
        List<ResponseReplaceRule> replaces;
        List<String> rewrites;
        synchronized (this) {
            int bits = 0;
            for (NetEventKind kind : kinds) {
                bits |= kind.bit();
            }
            if (typedEvents) bits |= NetEventKind.REQUEST_STARTED.bit() | NetEventKind.COMPLETED.bit()
                    | NetEventKind.RESPONSE_STARTED.bit() | NetEventKind.REDIRECTED.bit();
            if (typedBodies) bits |= NetEventKind.RESPONSE_STARTED.bit();
            mask = bits;
            bodies = typedBodies ? List.of("*") : bodyPatterns;
            if (requestCallbacks) {
                intercepts = List.of("*");
            } else {
                List<String> all = new ArrayList<>(interceptPatterns);
                for (String scheme : schemeCallbacks.keySet()) {
                    if (scheme.equals("http") || scheme.equals("https")) all.add(scheme + "://*");
                }
                intercepts = all;
            }
            replaces = replaceRules;
            rewrites = rewritePatterns;
        }
        BodyWriter writer = new BodyWriter()
                .i32(mask)
                .i32(bodies.size())
                .i32(intercepts.size())
                .i32(replaces.size())
                .i32(rewrites.size());
        for (String pattern : bodies) {
            writer.string(pattern);
        }
        for (String pattern : intercepts) {
            writer.string(pattern);
        }
        for (ResponseReplaceRule rule : replaces) {
            writer.string(rule.urlPattern()).bytes(rule.search()).bytes(rule.replacement());
        }
        for (String pattern : rewrites) {
            writer.string(pattern);
        }
        // Inform the host whether each of the three handlers is installed so unset handlers
        // fall back to CEF's default behavior instead of parking requests indefinitely.
        writer.u8(authConfigured ? 1 : 0)
                .u8(certificateHandler == null && !certificateCallback ? 0 : 1)
                .u8(clientCertificateHandler == null && !clientCertificateCallback ? 0 : 1);
        return transport.send(MessageType.NET_CONFIG, writer.toBytes()).thenAccept(response -> {
            if (response.type() == MessageType.ERROR) {
                throw new CompletionException(
                        new IOException("Host error: " + response.reader().string()));
            }
        });
    }

    // ---------------------------------------------------------------- Events pushed from the host

    /** Invoked by {@code Browser} on the event thread. Returns {@code false} for unrecognized message types so the caller can continue dispatching. */
    public boolean onEvent(Message message) {
        NetEvent event = switch (message.type()) {
            case MessageType.NET_REQUEST_STARTED ->
                    new NetEvent.RequestStarted(readRequest(message.reader()));
            case MessageType.NET_RESPONSE_STARTED -> {
                var reader = message.reader();
                long id = reader.i64();
                String url = reader.string();
                yield new NetEvent.ResponseStarted(id, url, readResponse(reader));
            }
            case MessageType.NET_REQUEST_REDIRECTED -> {
                var reader = message.reader();
                long id = reader.i64();
                String url = reader.string();
                String newUrl = reader.string();
                yield new NetEvent.RequestRedirected(id, url, newUrl, readResponse(reader));
            }
            case MessageType.NET_REQUEST_COMPLETED -> {
                var reader = message.reader();
                long id = reader.i64();
                String url = reader.string();
                RequestStatus status = RequestStatus.fromCode(reader.i32());
                long length = reader.i64();
                long sent = reader.i64();
                NetResponse completedResponse = readResponse(reader);
                int error = reader.remaining() >= 4 ? reader.i32() : 0;
                yield new NetEvent.RequestCompleted(id, url, status, length, sent, completedResponse, error);
            }
            case MessageType.NET_RESPONSE_BYTES -> {
                var reader = message.reader();
                long id = reader.i64();
                String url = reader.string();
                boolean last = reader.u8() != 0;
                yield new NetEvent.ResponseBytes(id, url, reader.bytes(), last);
            }
            case MessageType.NET_INTERCEPT -> {
                handleIntercept(message);
                yield null;
            }
            case MessageType.NET_REWRITE -> {
                handleRewrite(message);
                yield null;
            }
            case MessageType.NET_AUTH -> {
                handleAuth(message);
                yield null;
            }
            case MessageType.NET_COOKIE_ACCESS -> {
                handleCookieAccess(message);
                yield null;
            }
            case MessageType.NET_CERT_ERROR -> {
                handleCertError(message);
                yield null;
            }
            case MessageType.NET_CLIENT_CERT -> {
                handleClientCert(message);
                yield null;
            }
            default -> null;
        };
        if (event == null) {
            return false;
        }
        dispatchTyped(event);
        if (!userWants(event)) {
            return true;
        }
        for (Consumer<NetEvent> observer : observers) {
            try {
                observer.accept(event);
            } catch (RuntimeException e) {
                // Isolate observer exceptions so one failing listener neither breaks others nor terminates the event thread.
                System.err.println("[vlx-webview] Network event observer threw an exception: " + e);
            }
        }
        return true;
    }

    // ---------------------------------------------------------------- JxBrowser-style request callbacks and events

    /** Whether BeforeUrlRequest / BeforeStartTransaction / BeforeSendUploadData callbacks are active (broadening interception to all URLs). */
    private volatile boolean requestCallbacks;
    /** Whether JxBrowser-style event observers are registered (enabling request start/completion tracking). */
    private volatile boolean typedEvents;
    private final io.vlinx.webview.EventSubscriptions<io.vlinx.webview.net.event.NetworkEvent> typedSubscriptions =
            new io.vlinx.webview.EventSubscriptions<>();
    private final Map<Long, NetRequest> liveRequests = new java.util.concurrent.ConcurrentHashMap<>();
    /** Whether ResponseBytesReceived is subscribed (streaming all response bodies and tracking response MIME type/charset). */
    private volatile boolean typedBodies;
    private final Map<Long, NetResponse> liveResponses = new java.util.concurrent.ConcurrentHashMap<>();

    @Override
    public <E extends io.vlinx.webview.net.event.NetworkEvent> io.vlinx.webview.event.Subscription on(
            Class<E> eventClass, io.vlinx.webview.event.Observer<E> observer) {
        io.vlinx.webview.event.Subscription subscription = typedSubscriptions.register(eventClass, observer);
        if (subscribedClasses.add(eventClass)) {
            var listener = subscribeListener;
            if (listener != null) listener.accept(eventClass);
        }
        boolean bodies = eventClass.isAssignableFrom(io.vlinx.webview.net.event.ResponseBytesReceived.class);
        if (!typedEvents || (bodies && !typedBodies)) {
            typedEvents = true;
            if (bodies) typedBodies = true;
            pushConfig().exceptionally(e -> {
                System.err.println("[vlx-webview] Failed to send network event subscription: " + e);
                return null;
            });
        }
        return subscription;
    }

    /** Filters events for legacy {@link #addObserver} listeners according to their explicit subscriptions. */
    private boolean userWants(NetEvent event) {
        NetEventKind kind = event instanceof NetEvent.RequestStarted ? NetEventKind.REQUEST_STARTED
                : event instanceof NetEvent.ResponseStarted ? NetEventKind.RESPONSE_STARTED
                : event instanceof NetEvent.RequestRedirected ? NetEventKind.REDIRECTED
                : event instanceof NetEvent.RequestCompleted ? NetEventKind.COMPLETED : null;
        synchronized (this) {
            if (event instanceof NetEvent.ResponseBytes bytes) {
                // When full body streaming is enabled for JxBrowser-style events, legacy observers still only receive URLs matching their own bodyPatterns.
                return !typedBodies || matchesAny(bodyPatterns, bytes.url());
            }
            if (kind == null) return true;
            return kinds.contains(kind);
        }
    }

    private void dispatchTyped(NetEvent event) {
        if (!typedEvents) return;
        if (event instanceof NetEvent.RequestStarted started) {
            liveRequests.put(started.request().id(), started.request());
        } else if (event instanceof NetEvent.ResponseStarted response) {
            if (typedBodies) liveResponses.put(response.requestId(), response.response());
            typedSubscriptions.dispatch(new Started(this, liveUrlRequest(response.requestId(), response.url()),
                    response.response().status()));
        } else if (event instanceof NetEvent.RequestRedirected redirect) {
            typedSubscriptions.dispatch(new Redirect(this, liveUrlRequest(redirect.requestId(), redirect.url()),
                    redirect.response() == null ? 0 : redirect.response().status(), redirect.newUrl()));
        } else if (event instanceof NetEvent.ResponseBytes bytes && typedBodies && bytes.data().length > 0) {
            NetRequest request = liveRequests.get(bytes.requestId());
            NetResponse response = liveResponses.get(bytes.requestId());
            UrlRequestValue urlRequest = new UrlRequestValue(bytes.requestId(), bytes.url(),
                    request == null ? "" : request.method(),
                    request == null ? ResourceType.SUB_RESOURCE : request.resourceType(), 0, 0, browser);
            typedSubscriptions.dispatch(new BytesReceived(this, urlRequest,
                    response == null || response.mimeType().isEmpty() ? java.util.Optional.empty()
                            : java.util.Optional.of(MimeType.of(response.mimeType())),
                    response == null || response.charset().isEmpty() ? java.util.Optional.empty()
                            : java.util.Optional.of(response.charset()),
                    bytes.data().clone()));
        } else if (event instanceof NetEvent.RequestCompleted done) {
            liveResponses.remove(done.requestId());
            NetRequest request = liveRequests.remove(done.requestId());
            UrlRequestValue urlRequest = new UrlRequestValue(done.requestId(), done.url(),
                    request == null ? "" : request.method(),
                    request == null ? ResourceType.SUB_RESOURCE : request.resourceType(),
                    done.receivedContentLength(), done.sentContentLength(), browser);
            int code = done.status() == RequestStatus.SUCCESS && done.response() != null ? done.response().status() : 0;
            typedSubscriptions.dispatch(new Completed(this, urlRequest, code, UrlRequestStatus.of(done.status()),
                    NetError.fromCode(done.errorCode())));
            typedSubscriptions.dispatch(new Destroyed(this, urlRequest));
        }
    }

    private record UrlRequestValue(long idValue, String url, String method, ResourceType resourceType,
                                   long totalBytesReceived, long totalBytesSent, io.vlinx.webview.Browser owner)
            implements UrlRequest {
        @Override
        public Id id() {
            long value = idValue;
            return new RequestId(value);
        }

        @Override
        public java.util.Optional<io.vlinx.webview.Browser> browser() {
            return owner != null && owner.isAlive() ? java.util.Optional.of(owner) : java.util.Optional.empty();
        }
    }

    private record RequestId(long value) implements UrlRequest.Id { }

    private record Completed(Network network, UrlRequest urlRequest, int responseCode, UrlRequestStatus status, NetError errorCode)
            implements io.vlinx.webview.net.event.RequestCompleted { }

    private record Started(Network network, UrlRequest urlRequest, int responseCode) implements io.vlinx.webview.net.event.ResponseStarted { }

    private record Redirect(Network network, UrlRequest urlRequest, int responseCode, String newUrl)
            implements io.vlinx.webview.net.event.RedirectResponseCodeReceived { }

    /** Builds a {@code UrlRequest} by request ID using the method and resource type recorded at request start, or defaults if absent. */
    private UrlRequestValue liveUrlRequest(long id, String url) {
        NetRequest request = liveRequests.get(id);
        return new UrlRequestValue(id, url, request == null ? "" : request.method(),
                request == null ? ResourceType.SUB_RESOURCE : request.resourceType(), 0, 0, browser);
    }

    private record Destroyed(Network network, UrlRequest urlRequest) implements io.vlinx.webview.net.event.RequestDestroyed { }

    private record BytesReceived(Network network, UrlRequest urlRequest, java.util.Optional<MimeType> mimeType,
                                 java.util.Optional<String> charset, byte[] bytes)
            implements io.vlinx.webview.net.event.ResponseBytesReceived {
        @Override
        public byte[] data() {
            return bytes.clone();
        }
    }

    private static boolean matchesAny(List<String> patterns, String url) {
        for (String pattern : patterns) {
            String[] parts = pattern.split("\\*", -1);
            StringBuilder regex = new StringBuilder();
            for (int i = 0; i < parts.length; i++) {
                if (i > 0) regex.append(".*");
                regex.append(java.util.regex.Pattern.quote(parts[i]));
            }
            if (java.util.regex.Pattern.compile(regex.toString(), java.util.regex.Pattern.DOTALL).matcher(url).matches()) return true;
        }
        return false;
    }

    private boolean matchesUserPatterns(String url) {
        List<String> patterns;
        synchronized (this) {
            patterns = interceptPatterns;
        }
        if (patterns.isEmpty()) return true;
        for (String pattern : patterns) {
            // Match the native host's wildcard semantics: only '*' is treated as a wildcard; the rest is matched literally across the full URL.
            String[] parts = pattern.split("\\*", -1);
            StringBuilder regex = new StringBuilder();
            for (int i = 0; i < parts.length; i++) {
                if (i > 0) regex.append(".*");
                regex.append(java.util.regex.Pattern.quote(parts[i]));
            }
            if (java.util.regex.Pattern.compile(regex.toString(), java.util.regex.Pattern.DOTALL).matcher(url).matches()) {
                return true;
            }
        }
        return false;
    }

    /** Queries {@code BeforeUrlRequestCallback}, then {@code BeforeSendUploadDataCallback} and {@code BeforeStartTransactionCallback}; exceptions fall back to {@code proceed}. */
    private NetDecision askRequestCallbacks(NetRequest request) {
        UrlRequestValue urlRequest = new UrlRequestValue(request.id(), request.url(), request.method(),
                request.resourceType(), 0, 0, browser);
        var before = get(io.vlinx.webview.net.callback.BeforeUrlRequestCallback.class).orElse(null);
        if (before != null) {
            io.vlinx.webview.net.callback.BeforeUrlRequestCallback.Response response = null;
            try {
                response = before.on(() -> urlRequest);
            } catch (Throwable ignored) {
                // Matching JxBrowser: proceed if callback throws
            }
            if (response != null && response.isCancel()) return NetDecision.cancel();
            if (response != null && response.redirectUrl() != null) {
                return NetDecision.proceed(RequestOverride.builder().url(response.redirectUrl()).build());
            }
        }
        List<HttpHeader> requestHeaders = new ArrayList<>();
        for (Map.Entry<String, List<String>> entry : request.headers().entrySet()) {
            for (String value : entry.getValue()) requestHeaders.add(HttpHeader.of(entry.getKey(), value));
        }
        List<HttpHeader> headerSnapshot = List.copyOf(requestHeaders);
        RequestOverride.Builder override = null;
        var upload = get(io.vlinx.webview.net.callback.BeforeSendUploadDataCallback.class).orElse(null);
        if (upload != null && request.uploadData().length > 0) {
            UploadData data = typedUploadData(request.uploadData(), headerValue(headerSnapshot, "Content-Type"));
            io.vlinx.webview.net.callback.BeforeSendUploadDataCallback.Response response = null;
            try {
                response = upload.on(new io.vlinx.webview.net.callback.BeforeSendUploadDataCallback.Params() {
                    public UrlRequest urlRequest() { return urlRequest; }
                    public UploadData uploadData() { return data; }
                    public List<HttpHeader> httpHeaders() { return headerSnapshot; }
                });
            } catch (Throwable ignored) {
                // Proceed if callback throws
            }
            if (response != null && response.data() != null) {
                override = RequestOverride.builder().uploadData(wireBytes(response.data()));
                String type = UploadValues.forcedContentType(response.data());
                override.header("Content-Type", type == null ? "application/octet-stream" : type);
            }
        }
        var transaction = get(io.vlinx.webview.net.callback.BeforeStartTransactionCallback.class).orElse(null);
        if (transaction != null) {
            List<HttpHeader> snapshot = headerSnapshot;
            io.vlinx.webview.net.callback.BeforeStartTransactionCallback.Response response = null;
            try {
                response = transaction.on(new io.vlinx.webview.net.callback.BeforeStartTransactionCallback.Params() {
                    public UrlRequest urlRequest() { return urlRequest; }
                    public List<HttpHeader> httpHeaders() { return snapshot; }
                });
            } catch (Throwable ignored) {
                // Proceed if callback throws
            }
            if (response != null && response.headers() != null) {
                if (override == null) override = RequestOverride.builder();
                for (HttpHeader old : snapshot) {
                    if (response.headers().stream().noneMatch(h -> h.name().equalsIgnoreCase(old.name()))) {
                        override.removeHeader(old.name());
                    }
                }
                for (HttpHeader header : response.headers()) override.header(header.name(), header.value());
            }
        }
        return override == null ? NetDecision.proceed() : NetDecision.proceed(override.build());
    }

    /** Encodes outgoing upload bytes: form types encode according to their format, while others use {@code bytes()}. */
    private static byte[] wireBytes(UploadData data) {
        return UploadValues.body(data);
    }

    private static String headerValue(List<HttpHeader> headers, String name) {
        for (HttpHeader header : headers) if (header.name().equalsIgnoreCase(name)) return header.value();
        return "";
    }

    /** Reconstructs a typed {@link UploadData} instance ({@link FormData}, {@link TextData}, or {@link ByteData}) from raw bytes based on {@code Content-Type}. */
    private static UploadData typedUploadData(byte[] bytes, String contentType) {
        String type = contentType.toLowerCase(java.util.Locale.ROOT);
        if (type.startsWith("application/x-www-form-urlencoded")) {
            FormData.Builder form = FormData.newBuilder();
            String text = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
            for (String pair : text.split("&")) {
                if (pair.isEmpty()) continue;
                int eq = pair.indexOf('=');
                String key = java.net.URLDecoder.decode(eq < 0 ? pair : pair.substring(0, eq), java.nio.charset.StandardCharsets.UTF_8);
                String value = eq < 0 ? "" : java.net.URLDecoder.decode(pair.substring(eq + 1), java.nio.charset.StandardCharsets.UTF_8);
                form.addPair(FormData.Pair.of(key, value));
            }
            return form.build().associate(bytes, ContentType.parse(contentType));
        }
        if (type.startsWith("text/plain")) {
            return new UploadValues.Text(new String(bytes, java.nio.charset.StandardCharsets.UTF_8), bytes.clone(), ContentType.parse(contentType));
        }
        return contentType.isEmpty() ? ByteData.of(bytes) : ByteData.of(bytes, ContentType.parse(contentType));
    }

    /** Handles a cookie access check from the host network thread by querying {@code CanGetCookiesCallback} or {@code CanSetCookieCallback} on a callback thread (allowing on exception). */
    private void handleCookieAccess(Message message) {
        var reader = message.reader();
        long id = reader.i64();
        boolean saving = reader.u8() != 0;
        String url = reader.string();
        String name = reader.string(), value = reader.string(), domain = reader.string(), path = reader.string();
        boolean secure = reader.u8() != 0, httpOnly = reader.u8() != 0;
        callbackThreads.execute(() -> {
            boolean allow = true;
            try {
                String effectiveDomain = domain.isBlank() ? java.util.Objects.toString(java.net.URI.create(url).getHost(), "localhost") : domain;
                Cookie cookie = Cookie.newBuilder(effectiveDomain).name(name).value(value).path(path.isEmpty() ? "/" : path)
                        .secure(secure).httpOnly(httpOnly).build();
                if (saving) {
                    var callback = get(io.vlinx.webview.net.callback.CanSetCookieCallback.class).orElse(null);
                    if (callback != null) {
                        var response = callback.on(new io.vlinx.webview.net.callback.CanSetCookieCallback.Params() {
                            public String url() { return url; }
                            public Cookie cookie() { return cookie; }
                        });
                        allow = response == null || response.allows();
                    }
                } else {
                    var callback = get(io.vlinx.webview.net.callback.CanGetCookiesCallback.class).orElse(null);
                    if (callback != null) {
                        List<Cookie> cookies = List.of(cookie);
                        var response = callback.on(new io.vlinx.webview.net.callback.CanGetCookiesCallback.Params() {
                            public String url() { return url; }
                            public List<Cookie> cookies() { return cookies; }
                        });
                        allow = response == null || response.allows();
                    }
                }
            } catch (Throwable error) {
                allow = true;   // Matching JxBrowser: allow (can()) if callback throws
            }
            sendQuietly(MessageType.NET_COOKIE_ACCESS_RESULT, new BodyWriter().i64(id).u8(allow ? 1 : 0).toBytes(), "cookie access decision");
        });
    }

    private void handleIntercept(Message message) {
        var reader = message.reader();
        long interceptId = reader.i64();
        NetRequest request = readRequest(reader);
        var schemeCallback = schemeCallbacks.get(schemeOf(request.url()));
        if (schemeCallback != null) {
            // Query the scheme callback first; if it answers proceed, fall through to user interceptors and request callbacks.
            callbackThreads.execute(() -> {
                UrlRequestJobImpl job = askScheme(schemeCallback, urlRequestOf(request), request.uploadData(), headersOf(request.headers()));
                if (job != null) {
                    replyJob(interceptId, job);
                } else {
                    continueIntercept(interceptId, request, true);
                }
            });
            return;
        }
        continueIntercept(interceptId, request, false);
    }

    /** Evaluates the user interceptor and request callbacks. {@code viaScheme} is {@code true} when the request was initially intercepted due to a scheme callback. */
    private void continueIntercept(long interceptId, NetRequest request, boolean viaScheme) {
        if (viaScheme && !requestCallbacks) {
            List<String> patterns;
            synchronized (this) {
                patterns = interceptPatterns;
            }
            if (interceptor == null || patterns.isEmpty() || !matchesAny(patterns, request.url())) {
                reply(interceptId, NetDecision.proceed());
                return;
            }
        }
        NetInterceptor current = interceptor;
        Executor executor = interceptExecutor;
        if (requestCallbacks && (current == null || !matchesUserPatterns(request.url()))) {
            callbackThreads.execute(() -> reply(interceptId, askRequestCallbacks(request)));
            return;
        }
        if (current == null) {
            reply(interceptId, NetDecision.proceed());
            return;
        }
        Runnable task = () -> {
            NetDecision decision;
            try {
                decision = current.decide(request);
            } catch (RuntimeException e) {
                System.err.println("[vlx-webview] Network interceptor threw an exception; proceeding: "
                        + request.url() + ", " + e);
                decision = NetDecision.proceed();
            }
            reply(interceptId, decision == null ? NetDecision.proceed() : decision);
        };
        if (executor == null) {
            task.run();
        } else {
            executor.execute(task);
        }
    }

    private void reply(long interceptId, NetDecision decision) {
        BodyWriter writer = new BodyWriter().i64(interceptId);
        // Java 17 baseline does not support type patterns in switch statements, so use instanceof branches.
        if (decision instanceof NetDecision.Cancel) {
            writer.u8(1).u8(0);
        } else if (decision instanceof NetDecision.Respond respond) {
            writer.u8(2).u8(0);
            InterceptedResponse response = respond.response();
            writer.i32(response.status())
                    .string(response.statusText())
                    .string(response.mimeType())
                    .string(response.charset())
                    .i32(response.headers().size());
            for (Map.Entry<String, String> header : response.headers().entrySet()) {
                writer.string(header.getKey()).string(header.getValue());
            }
            writer.bytes(response.body()).i64(0);
        } else {
            RequestOverride override = decision instanceof NetDecision.Proceed proceed
                    ? proceed.override()
                    : null;
            writer.u8(0).u8(override == null ? 0 : 1);
            if (override != null) {
                writer.string(override.url())
                        .string(override.method())
                        .i32(override.setHeaders().size())
                        .i32(override.removeHeaders().size());
                for (Map.Entry<String, String> header : override.setHeaders().entrySet()) {
                    writer.string(header.getKey()).string(header.getValue());
                }
                for (String name : override.removeHeaders()) {
                    writer.string(name);
                }
                writer.u8(override.uploadData() == null ? 0 : 1);
                if (override.uploadData() != null) {
                    writer.bytes(override.uploadData());
                }
            }
        }
        // Host parse failures return an ERROR reply rather than throwing; log both host rejections
        // and send failures so parked requests do not hang silently.
        transport.send(MessageType.NET_DECISION, writer.toBytes()).thenAccept(response -> {
            if (response.type() == MessageType.ERROR) {
                System.err.println("[vlx-webview] Host rejected interception decision: "
                        + response.reader().string());
            }
        }).exceptionally(e -> {
            System.err.println("[vlx-webview] Failed to send interception decision: " + e);
            return null;
        });
    }

    /**
     * Handles a full upstream response forwarded by the host for rewriting. Always sends a reply so
     * the page request never hangs--if no rewriter is installed, an exception is thrown, or
     * {@code null} is returned, the response proceeds unmodified.
     */
    private void handleRewrite(Message message) {
        var reader = message.reader();
        long rewriteId = reader.i64();
        String url = reader.string();
        NetResponse response = readResponse(reader);
        byte[] body = reader.bytes();

        ResponseRewriter rewriter = responseRewriter;
        RewrittenResponse rewritten = null;
        if (rewriter != null) {
            try {
                rewritten = rewriter.rewrite(url, response, body);
            } catch (RuntimeException e) {
                System.err.println("[vlx-webview] Response rewriter threw an exception; leaving response unmodified: " + url + ", " + e);
            }
        }

        BodyWriter writer = new BodyWriter().i64(rewriteId);
        if (rewritten == null) {
            writer.u8(0);
        } else {
            writer.u8(1)
                    .i32(rewritten.status())
                    .string(rewritten.statusText())
                    .string(rewritten.mimeType())
                    .string(rewritten.charset())
                    .i32(rewritten.headers().size());
            for (Map.Entry<String, String> header : rewritten.headers().entrySet()) {
                writer.string(header.getKey()).string(header.getValue());
            }
            writer.bytes(rewritten.body());
        }
        sendQuietly(MessageType.NET_REWRITE_RESULT, writer.toBytes(), "response rewrite result");
    }

    private void handleAuth(Message message) {
        var reader = message.reader();
        long authId = reader.i64();
        AuthChallenge challenge = new AuthChallenge(reader.string(), reader.u8() != 0,
                reader.string(), reader.i32(), reader.string(), reader.string());

        authHandlers.dispatch(authId, challenge, credentials -> {
        BodyWriter writer = new BodyWriter().i64(authId);
        if (credentials == null) {
            writer.u8(0).string("").string("");
        } else {
            writer.u8(1).string(credentials.username()).string(credentials.password());
        }
        sendQuietly(MessageType.NET_AUTH_RESULT, writer.toBytes(), "authentication result");
        });
    }

    private void handleCertError(Message message) {
        var reader = message.reader();
        long certId = reader.i64();
        int errorCode = reader.i32();
        String url = reader.string();
        int certStatus = reader.i32();
        boolean mainFrame = reader.u8() != 0;
        Certificate certificate = readCertificate(reader);

        CertificateHandler handler = certificateHandler;
        if (handler == null) {
            askCertificateError(certId, url, errorCode, mainFrame, readTlsCertificate(certificate));
            return;
        }
        boolean allow = false;
        try {
            allow = handler.allow(new CertificateError(url, errorCode, certStatus, certificate, mainFrame));
        } catch (RuntimeException e) {
            System.err.println("[vlx-webview] Certificate handler threw an exception; denying: " + e);
        }
        sendCertDecision(certId, allow ? 1 : 0);
    }

    private void sendCertDecision(long certId, int decision) {
        sendQuietly(MessageType.NET_CERT_RESULT,
                new BodyWriter().i64(certId).u8(decision).toBytes(), "certificate decision");
    }

    /** Queries {@code CertificateErrorCallback} on a callback thread; denies if unset or if an exception is thrown before answering. */
    private void askCertificateError(long certId, String url, int errorCode, boolean mainFrame,
                                     io.vlinx.webview.net.tls.Certificate certificate) {
        var owner = browser;
        var callback = owner == null ? null
                : owner.get(io.vlinx.webview.browser.callback.CertificateErrorCallback.class).orElse(null);
        if (callback == null) {
            sendCertDecision(certId, 0);
            return;
        }
        var action = new io.vlinx.webview.browser.callback.CertificateErrorCallback.Action(
                decision -> sendCertDecision(certId, decision));
        NetError error = NetError.fromCode(errorCode);
        var params = new io.vlinx.webview.browser.callback.CertificateErrorCallback.Params() {
            public NetError error() { return error; }
            public String url() { return url; }
            public boolean isMainFrame() { return mainFrame; }
            public io.vlinx.webview.net.tls.Certificate certificate() { return certificate; }
        };
        callbackThreads.execute(() -> {
            try {
                callback.on(params, action);
            } catch (Throwable e) {
                if (!action.isClosed()) action.deny();
            }
        });
    }

    private static io.vlinx.webview.net.tls.Certificate readTlsCertificate(Certificate certificate) {
        if (certificate == null) {
            return io.vlinx.webview.net.tls.Certificates.fromDer(new byte[0], List.of());
        }
        return io.vlinx.webview.net.tls.Certificates.fromDer(certificate.der(),
                certificate.intermediateCertificates().stream().map(Certificate::der).toList());
    }

    private void handleClientCert(Message message) {
        var reader = message.reader();
        long certId = reader.i64();
        boolean proxy = reader.u8() != 0;
        String host = reader.string();
        int port = reader.i32();
        int count = reader.i32();
        List<Certificate> certificates = new ArrayList<>(Math.max(0, count));
        for (int i = 0; i < count; i++) {
            Certificate certificate = readCertificate(reader);
            if (certificate != null) {
                certificates.add(certificate);
            }
        }

        ClientCertificateHandler handler = clientCertificateHandler;
        if (handler == null) {
            askClientCertificate(certId, proxy, host, port, certificates);
            return;
        }
        int index = -1;
        try {
            index = handler.select(new ClientCertificateRequest(proxy, host, port,
                    List.copyOf(certificates)));
        } catch (RuntimeException e) {
            System.err.println("[vlx-webview] Client certificate handler threw an exception; canceling selection: " + e);
        }
        sendClientCert(certId, index);
    }

    private void sendClientCert(long certId, int index) {
        sendQuietly(MessageType.NET_CLIENT_CERT_RESULT,
                new BodyWriter().i64(certId).i32(index).toBytes(), "client certificate selection");
    }

    /** Queries {@code SelectClientCertificateCallback} on a callback thread; cancels if unset or if an exception is thrown before answering. */
    private void askClientCertificate(long certId, boolean proxy, String host, int port,
                                      List<Certificate> offered) {
        var owner = browser;
        var callback = owner == null ? null
                : owner.get(io.vlinx.webview.browser.callback.SelectClientCertificateCallback.class).orElse(null);
        if (callback == null) {
            sendClientCert(certId, -1);
            return;
        }
        List<io.vlinx.webview.net.tls.Certificate> certificates =
                offered.stream().map(Network::readTlsCertificate).toList();
        var action = new io.vlinx.webview.browser.callback.SelectClientCertificateCallback.Action(answer -> {
            int index = -1;
            if (answer instanceof Integer chosen && chosen < certificates.size()) {
                index = chosen;
            } else if (answer instanceof io.vlinx.webview.net.tls.ClientCertificate chosen) {
                // CEF only supports selecting from the offered list; match by raw DER bytes
                byte[] der = chosen.derEncodedValue();
                for (int i = 0; i < certificates.size(); i++) {
                    if (java.util.Arrays.equals(der, certificates.get(i).derEncodedValue())) {
                        index = i;
                        break;
                    }
                }
            }
            sendClientCert(certId, index);
        });
        HostPort hostPort = HostPortValue.of(host, port);
        String message = "Select a certificate to authenticate yourself to " + hostPort;
        var params = new io.vlinx.webview.browser.callback.SelectClientCertificateCallback.Params() {
            public String title() { return "Select a certificate"; }
            public String message() { return message; }
            public String selectActionText() { return "OK"; }
            public String cancelActionText() { return "Cancel"; }
            public boolean isProxy() { return proxy; }
            public HostPort hostPort() { return hostPort; }
            public List<io.vlinx.webview.net.tls.Certificate> certificates() { return certificates; }
        };
        callbackThreads.execute(() -> {
            try {
                callback.on(params, action);
            } catch (Throwable e) {
                if (!action.isClosed()) action.cancel();
            }
        });
    }

    private static Certificate readCertificate(BodyReader reader) {
        if (reader.u8() == 0) {
            return null;
        }
        String subject = reader.string();
        String commonName = reader.string();
        String issuer = reader.string();
        long from = reader.i64();
        long until = reader.i64();
        byte[] der = reader.bytes();
        // Intermediate certificates are transmitted as raw DER only; human-readable fields are parsed on the Java side
        int chainSize = reader.i32();
        List<Certificate> chain = new ArrayList<>();
        for (int i = 0; i < chainSize; i++) {
            Certificate intermediate = Certificate.fromDer(reader.bytes());
            if (intermediate != null) {
                chain.add(intermediate);
            }
        }
        return new Certificate(subject, commonName, issuer,
                from <= 0 ? null : Instant.ofEpochMilli(from),
                until <= 0 ? null : Instant.ofEpochMilli(until), der, chain);
    }

    /** Sends a reply that does not expect a return payload, logging any host rejection or transport error so parked requests do not hang silently. */
    private void sendQuietly(int type, byte[] body, String what) {
        transport.send(type, body).thenAccept(response -> {
            if (response.type() == MessageType.ERROR) {
                System.err.println("[vlx-webview] Host rejected " + what + ": "
                        + response.reader().string());
            }
        }).exceptionally(e -> {
            System.err.println("[vlx-webview] Failed to send " + what + ": " + e);
            return null;
        });
    }

    private static void requireOk(Message response) {
        if (response.type() == MessageType.ERROR) {
            throw new CompletionException(
                    new IOException("Host error: " + response.reader().string()));
        }
    }

    static NetRequest readRequest(BodyReader reader) {
        long id = reader.i64();
        String url = reader.string();
        String method = reader.string();
        String initiator = reader.string();
        ResourceType type = ResourceType.fromCode(reader.i32());
        boolean navigation = reader.u8() != 0;
        boolean download = reader.u8() != 0;
        Map<String, List<String>> headers = readHeaders(reader);
        byte[] upload = reader.bytes();
        return new NetRequest(id, url, method, initiator, type, navigation, download,
                headers, upload);
    }

    static NetResponse readResponse(BodyReader reader) {
        int status = reader.i32();
        String statusText = reader.string();
        String mimeType = reader.string();
        String charset = reader.string();
        return new NetResponse(status, statusText, mimeType, charset, readHeaders(reader));
    }

    private static Map<String, List<String>> readHeaders(BodyReader reader) {
        int count = reader.i32();
        Map<String, List<String>> headers = new LinkedHashMap<>();
        for (int i = 0; i < count; i++) {
            String name = reader.string();
            String value = reader.string();
            headers.computeIfAbsent(name, ignored -> new ArrayList<>()).add(value);
        }
        return Map.copyOf(headers);
    }
}
