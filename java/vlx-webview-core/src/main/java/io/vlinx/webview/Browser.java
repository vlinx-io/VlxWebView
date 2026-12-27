package io.vlinx.webview;

import io.vlinx.webview.dom.Dom;
import io.vlinx.webview.dom.DomException;
import io.vlinx.webview.dom.DomThreadException;
import io.vlinx.webview.dom.DomTransport;
import io.vlinx.webview.frame.Frame;
import io.vlinx.webview.ime.CompositionRange;
import io.vlinx.webview.cache.HttpAuthCache;
import io.vlinx.webview.cache.HttpCache;
import io.vlinx.webview.capture.ScreenCapture;
import io.vlinx.webview.dialog.JsDialogs;
import io.vlinx.webview.download.Downloads;
import io.vlinx.webview.fullscreen.FullScreen;
import io.vlinx.webview.media.Audio;
import io.vlinx.webview.media.MediaDevices;
import io.vlinx.webview.menu.ContextMenus;
import io.vlinx.webview.net.Network;
import io.vlinx.webview.net.NetTransport;
import io.vlinx.webview.permission.Permissions;
import io.vlinx.webview.plugin.PdfViewer;
import io.vlinx.webview.card.CreditCards;
import io.vlinx.webview.extensions.Extensions;
import io.vlinx.webview.password.PasswordStore;
import io.vlinx.webview.print.PrintDevices;
import io.vlinx.webview.protocol.Results;
import io.vlinx.webview.spellcheck.SpellChecker;
import io.vlinx.webview.suggestions.AutofillSuggestions;
import io.vlinx.webview.suggestions.Suggestion;
import io.vlinx.webview.user.UserDataProfiles;
import io.vlinx.webview.search.TextFinder;
import io.vlinx.webview.zoom.Zoom;
import io.vlinx.webview.scheme.SchemeHandler;
import io.vlinx.webview.scheme.SchemeRequest;
import io.vlinx.webview.scheme.SchemeResponse;
import io.vlinx.webview.ime.CompositionUnderline;
import io.vlinx.webview.ime.TextRange;
import io.vlinx.webview.protocol.BodyWriter;
import io.vlinx.webview.protocol.ControlChannel;
import io.vlinx.webview.protocol.Message;
import io.vlinx.webview.protocol.Results;
import io.vlinx.webview.protocol.MessageType;

import java.awt.Rectangle;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * A browser instance. When launched standalone, each instance runs in its own dedicated host
 * process with isolated shared memory, control channel, and CEF cache directory.
 *
 * <p>Typical usage:
 * <pre>{@code
 * try (Browser browser = Browser.launch(BrowserOptions.builder()
 *         .hostExecutable(hostPath)
 *         .url("https://example.com")
 *         .build())) {
 *     browser.addListener(event -> System.out.println(event));
 *     // Poll rendered frames from browser.frameBuffer()
 * }
 * }</pre>
 *
 * <p>Three resources must remain isolated per standalone instance to avoid colliding with CEF's
 * process singleton: the cache directory, the shared-memory frame file, and the control socket.
 * A singleton collision causes the new process to exit silently while forwarding requests to an
 * existing instance. All three paths are derived automatically from the instance ID.
 */
public final class Browser implements Closeable, io.vlinx.webview.event.Observable<BrowserEvent>,
        io.vlinx.webview.callback.Advisable<io.vlinx.webview.browser.callback.BrowserCallback> {

    private final BrowserOptions options;
    private final Path instanceDirectory;
    /** Directory holding shared-memory frame files: {@code <runtimeRoot>/frames/<id>} on Windows (see {@link #frameDirectory}), or the instance directory on other platforms. */
    private final Path frameDirectory;
    private final Path ownedSocketDirectory;
    /** Completed when the host reports that the underlying browser has been created ({@code BROWSER_CREATED}). */
    private final CompletableFuture<Void> created = new io.vlinx.webview.protocol.UiAwareFuture<>();
    /** Owning engine, or {@code null} for standalone instances started via {@link #launch} (dedicated host process). */
    private final Engine owningEngine;
    private final Process process;
    private final ControlChannel channel;
    /** Current shared-memory frame buffer. Replaced as a whole on resize, hence {@code volatile} rather than {@code final}. */
    private volatile FrameBuffer frames;
    private final Executor callbackExecutor;
    /** Thread of the built-in single-threaded event executor; host replies are also dispatched through the reader, so blocking on this thread would deadlock. */
    private volatile Thread eventThread;
    private final ExecutorService ownedExecutor;
    private final List<Consumer<BrowserEvent>> listeners = new CopyOnWriteArrayList<>();
    private final EventSubscriptions<BrowserEvent> eventSubscriptions = new EventSubscriptions<>();
    /** Separate subscription table for JxBrowser-style {@code browser.event} events so subscribers to all {@link BrowserEvent}s do not receive duplicates. */
    private final EventSubscriptions<BrowserEvent> typedEventSubscriptions = new EventSubscriptions<>();
    private final Map<String, JsFunction> jsFunctions = new ConcurrentHashMap<>();
    /** Java objects exposed to the page, keyed by object ID. Proxies in the page invoke back by ID. */
    private final Map<Long, Object> javaObjects = new ConcurrentHashMap<>();
    private final Map<Object, Long> javaObjectIds = java.util.Collections.synchronizedMap(new java.util.IdentityHashMap<>());
    private final java.util.concurrent.atomic.AtomicLong nextJavaObjectId = new java.util.concurrent.atomic.AtomicLong(1);
    /** Callbacks registered via {@code JsPromise.then}: subscription ID to {@code [onFulfilled, onRejected]}. */
    private final Map<Long, io.vlinx.webview.js.JsPromiseHandler[]> promiseHandlers = new ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicLong nextPromiseSubscription = new java.util.concurrent.atomic.AtomicLong(1);
    private final java.util.Set<Long> liveJsHandles = ConcurrentHashMap.newKeySet();
    /** Child frame ID owning each live JS handle (tracked per frame on the host as well); handles absent from this map belong to the main frame. */
    private final Map<Long, String> jsHandleFrames = new ConcurrentHashMap<>();
    /** Child frame ID associated with a Promise subscription so callback arguments inherit the right frame. */
    private final Map<Long, String> promiseFrames = new ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicLong nextNavigationWait = new java.util.concurrent.atomic.AtomicLong(1);
    private static final String JAVA_PROMISE_CALL = "\u0000promise";
    private final io.vlinx.webview.js.JsTransport jsTransport = new JsPipe();
    /** Internal bridge function name used by Java object proxies in the page. */
    private static final String JAVA_PROXY_CALL = "\u0000java";
    /** Internal bridge function name used by the overridden {@code window.print}. */
    private static final String PRINT_CALL = "\u0000print";
    /** Internal bridge function name used by {@code <input type="color">} when {@code SelectColorCallback} is set. */
    private static final String SELECT_COLOR_CALL = "\u0000selectColor";
    /** Script injected into each new document when {@code SelectColorCallback} is set; see {@link #selectColorCallbackChanged()}. */
    private volatile String colorHookJs;
    /** Internal bridge function name used by the overridden {@code window.close} when script-initiated window closing is enabled at runtime. */
    private static final String SCRIPT_CLOSE_CALL = "\u0000scriptClose";
    /** Script injected into each new document when {@code PrintCallback} is set: routes {@code window.print} to Java while keeping the original in {@code __vlxOriginalPrint}. */
    private volatile String printHookJs;
    /** Script injected into each new document when localStorage is disabled at runtime: makes {@code window.localStorage} return {@code null}, matching startup-time disablement. */
    private volatile String localStorageHookJs;
    /** Script injected into the main frame when script-initiated closing is allowed at runtime: calls the original {@code window.close} and notifies Java to close the browser. */
    private volatile String scriptCloseHookJs;

    private static final String LOCAL_STORAGE_OFF_JS = "(function(){var d=Object.getOwnPropertyDescriptor(window,'localStorage');"
            + "if(!d||window.__vlxLocalStorage)return;Object.defineProperty(window,'__vlxLocalStorage',{value:d,configurable:true});"
            + "Object.defineProperty(window,'localStorage',{configurable:true,enumerable:d.enumerable,get:function(){return null;}});})();";
    private static final String LOCAL_STORAGE_ON_JS = "(function(){var d=window.__vlxLocalStorage;if(!d)return;"
            + "Object.defineProperty(window,'localStorage',d);delete window.__vlxLocalStorage;})();";

    /**
     * Enables or disables {@code localStorage} at runtime (when not already disabled at instance creation).
     * Applies to subsequent document loads and immediately updates the current main-frame document.
     * <b>Internal use only</b>, called by {@link BrowserSettings}.
     */
    void localStorageDisabled(boolean disabled) {
        CompletableFuture<Void> sent;
        synchronized (this) {
            localStorageHookJs = disabled ? LOCAL_STORAGE_OFF_JS : null;
            executeJavaScript(disabled ? LOCAL_STORAGE_OFF_JS : LOCAL_STORAGE_ON_JS).exceptionally(e -> null);
            sent = sendInjections();
        }
        awaitInjections(sent, "localStorage toggle script");
    }

    /**
     * Allows or disallows scripts to close windows at runtime (when not already allowed at instance creation).
     * When allowed, {@code window.close()} in the main frame invokes the original method and asks Java to close
     * the browser, matching startup behavior. <b>Internal use only</b>, called by {@link BrowserSettings}.
     */
    void scriptsCloseWindowsAllowed(boolean allowed) {
        awaitInjections(installScriptCloseHook(allowed), "script window-close hook");
    }

    private synchronized CompletableFuture<Void> installScriptCloseHook(boolean allowed) {
        scriptsCloseAllowed = allowed;
        if (allowed && scriptCloseHookJs == null) {
            String object = "\"" + options.jsObjectName().replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
            scriptCloseHookJs = "(function(){if(window!==window.top||window.__vlxCloseHook)return;"
                    + "Object.defineProperty(window,'__vlxCloseHook',{value:1});var original=window.close;"
                    + "window.close=function(){var r=original.apply(window,arguments);window[" + object + "]['\\u0000scriptClose']();return r;};})();";
            executeJavaScript(scriptCloseHookJs).exceptionally(e -> null);
            return sendInjections();
        }
        return null;
    }

    private volatile boolean scriptsCloseAllowed;

    /** Invoked when the page calls {@code window.close()}: closes the browser if script-initiated closing is allowed at runtime. */
    private Object onScriptClose(List<Object> arguments) {
        if (scriptsCloseAllowed && isAlive()) CompletableFuture.runAsync(this::close);
        return null;
    }
    private final Map<String, SchemeHandler> schemeHandlers = new ConcurrentHashMap<>();
    private final AtomicBoolean closing = new AtomicBoolean();
    private final AtomicBoolean terminationReported = new AtomicBoolean();
    private final AtomicBoolean retainRuntimeDiagnostic = new AtomicBoolean();
    private volatile String runtimeTerminationSignal = "UNKNOWN";
    private String firstDiagnosticPhase;
    private String firstObservedHostExit = "UNKNOWN";
    private boolean firstObservedHostAlive;
    private final ClosingListeners closingListeners = new ClosingListeners(
            java.util.concurrent.ForkJoinPool.commonPool());
    private final Dom dom = new Dom(new DomPipe(), this::sendOnChannel, this::executeJavaScript);
    /**
     * Network subsystem. Initialized in the constructor because it requires {@code channel},
     * whereas field initializers run before {@code channel} is assigned.
     */
    private final Network network;
    /** Like {@code network}, these services depend on {@code channel} and are constructed in the constructor. */
    private final Zoom zoom;
    private final TextFinder textFinder;
    private final FullScreen fullScreen;
    private final HttpCache httpCache;
    private final HttpAuthCache httpAuthCache;
    private final Permissions permissions;
    private final Downloads downloads;
    private final JsDialogs jsDialogs;
    private final FileDialogHandlers fileDialogs;
    private final BrowserSettings settings;
    private final ScreenCapture screenCapture;
    private final PrintDevices printers;
    private final Audio audio;
    private final MediaDevices mediaDevices;
    private final PdfViewer pdfViewer;
    private final ContextMenus contextMenu;
    /** Services backed by the custom engine patch set: spell checking, autofill stores, and Chrome extensions. */
    private final SpellChecker spellChecker;
    private final UserDataProfiles userDataProfiles;
    private final CreditCards creditCards;
    private final PasswordStore passwordStore;
    private final Extensions extensions;
    private final AutofillSuggestions autofillSuggestions;
    /**
     * Lazily created executor for the DOM async escape hatch.
     *
     * <p>Single-threaded by design so queued async DOM operations on the same page execute
     * deterministically in submission order. Callers needing concurrent DOM operations can invoke
     * synchronous DOM methods from multiple threads directly.
     */
    private volatile ExecutorService domExecutor;

    /**
     * Current popup overlay state (such as {@code <select>} dropdowns). Written on the event thread
     * and read on the UI rendering thread, hence {@code volatile}. See {@link PopupLayer}.
     */
    private volatile PopupLayer popup = PopupLayer.HIDDEN;

    // Latest state reported by the host, cached so callers do not have to attach listeners just to track it.
    private volatile String title = "";
    private volatile String url = "";
    /** URL of the most recent main-frame load failure, used to synthesize an address update once the engine error page finishes loading. */
    private volatile String failedMainUrl;
    /** Main-frame URLs currently showing an engine error page, used to mark error entries in navigation history. */
    private final java.util.Set<String> errorPageUrls = ConcurrentHashMap.newKeySet();
    private volatile boolean loading;
    private volatile boolean canGoBack;
    private volatile boolean canGoForward;

    /** File inside the instance directory where the host writes the shared GPU texture handle in shared-texture mode. */
    public static final String GPU_HANDOFF_FILE = "frame.gpu";

    /**
     * Starts a dedicated host process and connects to it. When this method returns, the control
     * channel is established, though the initial page may still be loading; listen for
     * {@link BrowserEvent.LoadFinished} for completion and poll frames via {@link #frameBuffer()}.
     */
    public static Browser launch(BrowserOptions options) throws IOException {
        Path hostExecutable = options.hostExecutable();
        if (hostExecutable == null || !Files.isRegularFile(hostExecutable)) {
            throw new MissingDependencyException("Host executable not found: " + hostExecutable
                    + ". Specify via BrowserOptions.hostExecutable(path), EngineOptions.chromiumDir(dir), or -Dvlxwebview.host=<path>");
        }
        if (!Files.isExecutable(hostExecutable)) {
            throw new MissingDependencyException("Host executable is not executable: " + hostExecutable);
        }
        Path instanceDirectory = options.runtimeDirectory().resolve(options.instanceId());
        Path shmPath = frameDirectory(options.runtimeDirectory(), instanceDirectory).resolve("frame.shm");
        Path cachePath = instanceDirectory.resolve("cef-cache");
        io.vlinx.webview.profile.Profile profile = options.profile();
        Path claimed = null;
        if (profile != null && profile.engine() != null) {
            throw new IllegalArgumentException("Profile '" + profile.name() + "' belongs to an Engine; open via profile.newBrowser() or engine.newBrowser(options)");
        }
        if (profile != null && !profile.isIncognito()) {
            if (!profile.browsers().isEmpty()) {
                throw new IllegalStateException("Profile '" + profile.name()
                        + "' is already in use by another instance; Chromium does not allow two processes to open the same profile directory simultaneously. Close the existing instance first.");
            }
            cachePath = profile.directory();
        } else if (options.engine().userDataDir() != null) {
            cachePath = options.engine().userDataDir().toAbsolutePath().normalize();
            if (!USER_DATA_DIRS_IN_USE.add(cachePath)) {
                throw new IllegalStateException("User data directory is already in use by another instance: " + cachePath
                        + "; Chromium does not allow two processes to open the same directory simultaneously. Close the existing instance first.");
            }
            claimed = cachePath;
        }
        try {
            Browser browser = launchClaimed(options, instanceDirectory, shmPath, cachePath);
            browser.claimedUserDataDir = claimed;
            return browser;
        } catch (IOException | RuntimeException | Error failure) {
            if (claimed != null) USER_DATA_DIRS_IN_USE.remove(claimed);
            throw failure;
        }
    }

    /** Second half of {@link #launch} after directories are resolved: creates directories and shared memory, spawns the host, and connects. */
    private static Browser launchClaimed(BrowserOptions options, Path instanceDirectory, Path shmPath, Path cachePath) throws IOException {

        Files.createDirectories(instanceDirectory);
        Files.createDirectories(cachePath);
        // The initial shared-memory file is created and zeroed by Java; the host only maps it so stale frames from a prior run are never read.
        // Sized in physical pixels: a 1280x800 viewport on a 2x Retina display maps to a 2560x1600 pixel buffer.
        int scalePermille = FrameBuffer.toScalePermille(options.deviceScaleFactor());
        FrameBuffer.createFile(shmPath,
                FrameBuffer.physicalPixels(options.width(), scalePermille),
                FrameBuffer.physicalPixels(options.height(), scalePermille));

        // Fall back to JxBrowser-style EngineOptions.remoteDebuggingPort when devToolsPort is unset on BrowserOptions.
        int requestedPort = options.devToolsPort() >= 0 ? options.devToolsPort()
                : options.engine().remoteDebuggingPort().orElse(-1);
        int devToolsPort = resolveDevToolsPort(requestedPort);
        Path socketDirectory = controlSocketDirectory(instanceDirectory);
        Path socketPath = socketDirectory.resolve("control.sock");
        Process process;
        try {
            process = startHost(options, instanceDirectory, shmPath, socketPath, cachePath, devToolsPort);
        } catch (IOException | RuntimeException error) {
            if (!socketDirectory.equals(instanceDirectory)) deleteRecursively(socketDirectory);
            throw error;
        }
        try {
            return new Browser(options, instanceDirectory, process, shmPath, socketPath, null);
        } catch (IOException | RuntimeException e) {
            process.destroyForcibly();
            try {
                process.waitFor(2, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            if (!process.isAlive() && !socketDirectory.equals(instanceDirectory)) {
                deleteRecursively(socketDirectory);
            }
            // Keep the failed instance directory so raw startup diagnostics are not wiped before they can be inspected.
            // Normal runtime directory cleanup on close() is unaffected.
            IOException diagnostic = new IOException("Host startup failed; diagnostics saved in "
                    + instanceDirectory + " (host.log / startup-error.txt)", e);
            if (e instanceof IOException) {
                throw diagnostic;
            }
            e.addSuppressed(diagnostic);
            throw e;
        }
    }

    /**
     * Creates a browser inside an existing engine host process: places the instance directory
     * (shared memory and control socket) under the engine directory, asks the host via the engine
     * channel to create the browser and start listening, then connects its control channel.
     * The cache directory is owned by the engine rather than this browser directory.
     */
    static Browser launchInEngine(Engine engine, BrowserOptions options, Process process, Path engineDirectory,
                                  ControlChannel engineChannel) throws IOException {
        Path instanceDirectory = engineDirectory.resolve(options.instanceId());
        Files.createDirectories(instanceDirectory);
        Path shmPath = frameDirectory(engineDirectory.getParent(), instanceDirectory).resolve("frame.shm");
        int scalePermille = FrameBuffer.toScalePermille(options.deviceScaleFactor());
        FrameBuffer.createFile(shmPath,
                FrameBuffer.physicalPixels(options.width(), scalePermille),
                FrameBuffer.physicalPixels(options.height(), scalePermille));
        Path socketDirectory = controlSocketDirectory(instanceDirectory);
        Path socketPath = socketDirectory.resolve("control.sock");
        List<String> args = new ArrayList<>();
        args.add("--vlx-instance-id=" + options.instanceId());
        args.add("--vlx-shm-path=" + shmPath);
        args.add("--vlx-socket-path=" + socketPath);
        args.add("--vlx-width=" + options.width());
        args.add("--vlx-height=" + options.height());
        args.add("--vlx-scale-permille=" + scalePermille);
        args.add("--vlx-url=" + options.url());
        int profileId = options.profile().engineProfileId();
        if (profileId > 0) args.add("--vlx-profile=" + profileId);
        if (options.traceInput()) args.add("--vlx-trace-input");
        if (options.renderingMode() == RenderingMode.HARDWARE_ACCELERATED) args.add("--vlx-windowed");
        if (options.frameRate() > 0) args.add("--vlx-frame-rate=" + options.frameRate());
        String settings = options.settings().encode();
        if (!settings.isEmpty()) args.add("--vlx-settings=" + settings);
        io.vlinx.webview.protocol.BodyWriter body = new io.vlinx.webview.protocol.BodyWriter().i32(args.size());
        for (String arg : args) body.string(arg);
        try {
            try {
                engineChannel.request(MessageType.ENGINE_NEW_BROWSER, body.toBytes())
                        .get(options.startupTimeout().toMillis(), TimeUnit.MILLISECONDS);
            } catch (java.util.concurrent.ExecutionException e) {
                throw new IOException("Engine failed to create browser: " + e.getCause().getMessage(), e.getCause());
            } catch (java.util.concurrent.TimeoutException e) {
                throw new IOException("Timed out waiting for engine to create browser", e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted while waiting for engine to create browser", e);
            }
            Browser browser = new Browser(options, instanceDirectory, process, shmPath, socketPath, engine);
            // Browser creation inside an engine is asynchronous (especially on first disk profile load); wait until ready so immediate navigation finds the main frame.
            try {
                browser.created.get(options.startupTimeout().toMillis(), TimeUnit.MILLISECONDS);
            } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
                browser.close();
                throw new IOException("Timed out waiting for engine to create browser", e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                browser.close();
                throw new IOException("Interrupted while waiting for engine to create browser", e);
            }
            return browser;
        } catch (IOException | RuntimeException failure) {
            deleteRecursively(instanceDirectory);
            if (!shmPath.getParent().equals(instanceDirectory)) deleteRecursively(shmPath.getParent());
            if (!socketDirectory.equals(instanceDirectory)) deleteRecursively(socketDirectory);
            throw failure;
        }
    }

    // Keep runtime data where the caller chose it. Only the AF_UNIX endpoint
    // needs a short pathname; 103 UTF-8 bytes fits the smallest supported host
    // sockaddr_un. Each fallback is an independently created private directory.
    static Path controlSocketDirectory(Path instanceDirectory) throws IOException {
        if (socketPathBytes(instanceDirectory.resolve("control.sock")) <= 103) {
            return instanceDirectory;
        }
        List<Path> candidates = new ArrayList<>();
        String javaTemp = System.getProperty("java.io.tmpdir");
        if (javaTemp != null && !javaTemp.isBlank()) candidates.add(Path.of(javaTemp));
        if (java.io.File.separatorChar == '/') {
            candidates.add(Path.of("/tmp"));
        } else {
            for (String name : List.of("TEMP", "TMP")) {
                String value = System.getenv(name);
                if (value != null && !value.isBlank()) candidates.add(Path.of(value));
            }
        }
        IOException failure = new IOException("Unable to create a control socket path within 103 UTF-8 bytes");
        for (Path candidate : candidates) {
            // Leave room for the random private directory and control.sock.
            if (socketPathBytes(candidate.toAbsolutePath()) > 60 || !Files.isDirectory(candidate)) continue;
            try {
                Path directory = Files.createTempDirectory(candidate, "vlx-ctl-").toAbsolutePath();
                if (socketPathBytes(directory.resolve("control.sock")) <= 103) return directory;
                Files.delete(directory);
            } catch (IOException error) {
                failure.addSuppressed(error);
            }
        }
        throw failure;
    }

    private static int socketPathBytes(Path path) {
        return path.toAbsolutePath().toString().getBytes(StandardCharsets.UTF_8).length;
    }

    /**
     * Resolves the remote debugging port. A negative value disables remote debugging;
     * {@code 0} picks an available port >= 10000.
     *
     * <p>An ephemeral port is probed by binding and closing a local socket. Because another
     * process could theoretically claim the port before the host binds it, the authoritative
     * bound port is read back by the host from {@code DevToolsActivePort} and returned by
     * {@link #devToolsInfo()}.
     */
    static int resolveDevToolsPort(int configured) throws IOException {
        if (configured != 0) {
            return Math.max(configured, 0);
        }
        for (int attempt = 0; attempt < 50; attempt++) {
            try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
                int port = socket.getLocalPort();
                if (port >= 10000) {
                    return port;
                }
            }
        }
        throw new IOException("Unable to find an available remote debugging port >= 10000");
    }

    private static Process startHost(BrowserOptions options,
                                     Path instanceDirectory,
                                     Path shmPath,
                                     Path socketPath,
                                     Path cachePath,
                                     int devToolsPort) throws IOException {
        List<String> command = new ArrayList<>();
        command.add(options.hostExecutable().toString());
        command.add("--vlx-instance-id=" + options.instanceId());
        command.add("--vlx-shm-path=" + shmPath);
        command.add("--vlx-socket-path=" + socketPath);
        command.add("--vlx-cache-path=" + cachePath);
        command.add("--vlx-width=" + options.width());
        command.add("--vlx-height=" + options.height());
        command.add("--vlx-scale-permille=" + FrameBuffer.toScalePermille(options.deviceScaleFactor()));
        command.add("--vlx-url=" + options.url());
        command.add("--vlx-js-object=" + options.jsObjectName());
        command.add("--vlx-devtools-port=" + devToolsPort);
        // Custom schemes must be passed at startup: CEF requires registration before engine initialization.
        for (String scheme : allCustomSchemes(options)) {
            command.add("--vlx-scheme=" + scheme);
        }
        if (options.traceInput()) {
            command.add("--vlx-trace-input");
        }
        if (options.frameRate() > 0) {
            command.add("--vlx-frame-rate=" + options.frameRate());
        }
        // Initial browser settings encoded as k=v;k=v, decoded on the host by browser_settings_spec.cc.
        String settings = options.settings().encode();
        if (!settings.isEmpty()) {
            command.add("--vlx-settings=" + settings);
        }
        // Engine-level startup options encoded as k=v;k=v, decoded on the host by engine_spec.cc.
        String engine = options.engine().encode();
        if (options.profile() != null && options.profile().isIncognito()) {
            engine = engine.isEmpty() ? "incognito=1" : engine + ";incognito=1";
        }
        if (!engine.isEmpty()) {
            command.add("--vlx-engine=" + engine);
        }
        if (options.renderingMode() == RenderingMode.HARDWARE_ACCELERATED) {
            command.add("--vlx-windowed");
        }
        if (options.sharedTexture()) {
            command.add("--vlx-shared-texture");
            command.add("--vlx-gpu-handoff-path=" + instanceDirectory.resolve(GPU_HANDOFF_FILE));
        }

        ProcessBuilder builder = new ProcessBuilder(command);
        // Chromium reads Google API credentials and timezone overrides from environment variables.
        EngineOptions engineOptions = options.engine();
        engineOptions.googleApiKey().ifPresent(v -> builder.environment().put("GOOGLE_API_KEY", v));
        engineOptions.googleDefaultClientId().ifPresent(v -> builder.environment().put("GOOGLE_DEFAULT_CLIENT_ID", v));
        engineOptions.googleDefaultClientSecret().ifPresent(v -> builder.environment().put("GOOGLE_DEFAULT_CLIENT_SECRET", v));
        engineOptions.timeZone().ifPresent(zone -> builder.environment().put("TZ", zone.getId()));
        if (options.inheritHostOutput()) {
            builder.inheritIO();
        } else {
            // Write per-instance host logs to separate files so concurrent instances do not interleave output.
            builder.redirectErrorStream(true);
            builder.redirectOutput(instanceDirectory.resolve("host.log").toFile());
        }
        return builder.start();
    }

    private Browser(BrowserOptions options,
                    Path instanceDirectory,
                    Process process,
                    Path shmPath,
                    Path socketPath,
                    Engine owningEngine) throws IOException {
        this.options = options;
        this.owningEngine = owningEngine;
        this.instanceDirectory = instanceDirectory;
        this.frameDirectory = shmPath.getParent();
        this.ownedSocketDirectory = socketPath.getParent().equals(instanceDirectory)
                ? null : socketPath.getParent();
        this.process = process;

        if (options.callbackExecutor() != null) {
            this.ownedExecutor = null;
            this.callbackExecutor = options.callbackExecutor();
        } else {
            this.ownedExecutor = Executors.newSingleThreadExecutor(runnable -> {
                Thread thread = new Thread(runnable, "vlx-" + options.instanceId() + "-events");
                thread.setDaemon(true);
                eventThread = thread;
                return thread;
            });
            this.callbackExecutor = this.ownedExecutor;
        }

        // Attach listeners before connecting: the host immediately emits BROWSER_CREATED upon connection.
        this.listeners.addAll(options.listeners());
        this.schemeHandlers.putAll(options.schemeHandlers());

        this.channel = ControlChannel.connect(
                socketPath,
                options.startupTimeout(),
                "vlx-" + options.instanceId(),
                callbackExecutor,
                new ControlChannel.Handler() {
                    @Override
                    public void onEvent(Message message) {
                        handleEvent(message);
                    }

                    @Override
                    public void onDisconnected(Throwable cause) {
                        if (!closing.get()) retainRuntimeDiagnostic.set(true);
                        reportTermination(BrowserEvent.Signal.CONTROL_CHANNEL_CLOSED);
                    }
                }, process, instanceDirectory.resolve("startup-error.txt"));

        this.network = new Network(new NetTransport() {
            @Override
            public CompletableFuture<io.vlinx.webview.protocol.Message> send(int type, byte[] body) {
                return channel.request(type, body);
            }

            @Override
            public boolean isReaderThread() {
                return mustNotBlock();
            }
        });
        this.network.userAgentSource(() -> executeJavaScript("navigator.userAgent"));
        this.dom.mainFrame().attachBrowser(this);
        this.zoom = new Zoom(channel::request);
        this.textFinder = new TextFinder(channel::request);
        this.textFinder.attachBrowser(this);
        this.fullScreen = new FullScreen(channel::request);
        this.httpCache = new HttpCache(channel::request);
        this.permissions = new Permissions(channel::request);
        this.downloads = new Downloads(channel::request);
        this.jsDialogs = new JsDialogs(channel::request);
        this.fileDialogs = new FileDialogHandlers(channel::request);
        this.httpAuthCache = new HttpAuthCache(channel::request, this::mustNotBlock);
        this.settings = options.settings();
        this.screenCapture = new ScreenCapture(channel::request);
        this.mediaCasting = new io.vlinx.webview.cast.MediaCasting(channel::request);
        this.permissions.frameResolver(frameId -> frameId.isEmpty() ? dom.mainFrame() : frameOf(frameId, false, "", ""));
        this.permissions.pageUrl(this::url);
        this.network.owner(this);
        // Install HTTP/HTTPS scheme callbacks before returning so immediate navigations are intercepted.
        this.network.useSchemeCallbacks(options.engine().schemes()).join();
        this.zoom.owner(this, this::mustNotBlock);
        this.fullScreen.owner(this, this::mustNotBlock);
        this.screenCapture.frameResolver(this::mainFrameIfSameOrigin);
        this.downloads.frameResolver(this::mainFrameIfSameOrigin);
        this.downloads.readerThread(this::mustNotBlock);
        if (options.profile() != null) {
            options.profile().attach(this);
        }
        this.printers = new PrintDevices(channel::request);
        this.audio = new Audio(channel::request);
        this.mediaDevices = new MediaDevices(this::executeJavaScript);
        this.pdfViewer = new PdfViewer(channel::request);
        this.contextMenu = new ContextMenus(channel::request);
        this.spellChecker = new SpellChecker(channel::request);
        this.userDataProfiles = new UserDataProfiles(channel::request);
        this.creditCards = new CreditCards(channel::request);
        this.passwordStore = new PasswordStore(channel::request);
        this.userDataProfiles.blockingGuard(this::mustNotBlock);
        this.creditCards.blockingGuard(this::mustNotBlock);
        this.passwordStore.blockingGuard(this::mustNotBlock);
        this.spellChecker.blockingGuard(this::mustNotBlock);
        this.extensions = new Extensions(channel::request, this::mustNotBlock);
        // Bind profile-scoped services to the browser's profile (ProfileService.profile()), or leave null for standalone browsers without a profile.
        io.vlinx.webview.profile.Profile ownProfile = options.profile();
        if (ownProfile != null) {
            network.profile(ownProfile);
            httpCache.profile(ownProfile);
            httpAuthCache.profile(ownProfile);
            permissions.profile(ownProfile);
            downloads.profile(ownProfile);
            zoom.zoomLevels().profile(ownProfile);
            mediaCasting.profile(ownProfile);
            spellChecker.profile(ownProfile);
            passwordStore.profile(ownProfile);
            extensions.profile(ownProfile);
        }
        this.autofillSuggestions = new AutofillSuggestions(channel::request);

        int scalePermille = FrameBuffer.toScalePermille(options.deviceScaleFactor());
        try {
            this.frames = FrameBuffer.open(shmPath,
                    FrameBuffer.physicalPixels(options.width(), scalePermille),
                    FrameBuffer.physicalPixels(options.height(), scalePermille),
                    options.width(), options.height(), scalePermille);
        } catch (IOException e) {
            channel.close();
            throw e;
        }

        // Popup policy is mutable at runtime rather than a CLI flag; sync non-default values at startup.
        if (options.popupPolicy() != PopupPolicy.NAVIGATE_IN_PLACE) {
            setPopupPolicy(options.popupPolicy());
        }

        // Secondary host-termination signal: whichever of socket disconnect or process exit arrives first triggers notification.
        process.onExit().thenRun(() -> reportTermination(BrowserEvent.Signal.PROCESS_EXITED));
    }

    /**
     * Returns the page's main frame, which serves as the entry point to the DOM
     * ({@code browser.mainFrame().flatMap(Frame::document)}).
     *
     * <p>Empty if the browser is closed. Note that frame presence is independent of whether a
     * page has finished loading: the main frame exists while the browser is alive; check
     * {@link Frame#document()} for the loaded document.
     */
    public Optional<Frame> mainFrame() {
        return isAlive() ? Optional.of(dom.mainFrame()) : Optional.empty();
    }

    public String instanceId() {
        return options.instanceId();
    }

    /** Host process PID, useful for diagnostics and verification tests. */
    public long hostProcessId() {
        return process.pid();
    }

    /** Per-instance runtime directory containing shared memory, control socket, CEF cache, and host logs. */
    public Path instanceDirectory() {
        return instanceDirectory;
    }

    /**
     * Returns the reader side of the current shared-memory frame buffer for polling new frames.
     *
     * <p>After a resize negotiation completes, this method returns a <b>new instance</b>. Frame
     * consumers should re-fetch it on each poll rather than caching the reference; a changed
     * reference signals that the backing region changed and any local image buffer must be rebuilt.
     */
    public FrameBuffer frameBuffer() {
        return frames;
    }

    /**
     * Returns all frames in the page, with the main frame first. Corresponds to JxBrowser's
     * {@code Browser.frames()}. Blocks synchronously for the host response (up to 30 seconds)
     * and must not be called on the control channel reader thread; use {@link #allFrames()} for
     * non-blocking access.
     */
    public List<Frame> frames() {
        return awaitSync(allFrames(), "frame list");
    }

    /**
     * Negotiates a new viewport size and device scale factor.
     *
     * <p>Three-step handshake: Java sends the new dimensions, the host allocates a new shared-memory
     * region and replies with its filename, and Java maps the new region before closing the old one.
     * The previous region remains valid and readable throughout, so UI toolkits can continue painting
     * the last frame without flashing blank.
     *
     * <p>Dragging a window border generates dozens of resize events; callers should debounce rapid
     * resizes (as {@code BrowserPanel} does with a 100 ms delay).
     *
     * @param logicalWidth  viewport width in logical pixels (DIP)
     * @param logicalHeight viewport height in logical pixels (DIP)
     * @param scaleFactor   device scale factor (e.g. {@code 1.0} for standard displays, {@code 2.0} for Retina)
     */
    public CompletableFuture<Void> resize(int logicalWidth, int logicalHeight, double scaleFactor) {
        if (logicalWidth <= 0 || logicalHeight <= 0) {
            return CompletableFuture.failedFuture(
                    new IllegalArgumentException("Size must be positive, got " + logicalWidth + "x" + logicalHeight));
        }
        byte[] body = new BodyWriter()
                .i32(logicalWidth)
                .i32(logicalHeight)
                .i32(FrameBuffer.toScalePermille(scaleFactor))
                .toBytes();
        return channel.request(MessageType.RESIZE, body).thenAccept(this::adoptRegion);
    }

    /**
     * Resizes the viewport (in logical pixels) while preserving the current scale factor, waiting
     * synchronously until the host adopts the new frame region. Corresponds to JxBrowser's {@code resize(int, int)}.
     *
     * @throws IllegalArgumentException if {@code width} or {@code height} is not positive
     */
    public void resize(int width, int height) {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("Size must be positive, got " + width + "x" + height);
        }
        awaitSync(resize(width, height, frames.scaleFactor()), "resize");
    }

    /** Same as {@link #resize(int, int)}. */
    public void resize(io.vlinx.webview.ui.Size size) {
        java.util.Objects.requireNonNull(size, "size");
        resize(size.width(), size.height());
    }

    /** Current viewport size in logical pixels. */
    public io.vlinx.webview.ui.Size size() {
        FrameBuffer current = frames;
        return io.vlinx.webview.ui.Size.of(current.logicalWidth(), current.logicalHeight());
    }

    /**
     * Captures a copy of the current rendered frame in physical pixels (premultiplied BGRA).
     * Corresponds to JxBrowser's {@code bitmap()}. Does not disturb UI component frame polling.
     *
     * @throws IllegalStateException if concurrent host writes prevent capturing a consistent frame
     */
    public io.vlinx.webview.ui.Bitmap bitmap() {
        FrameBuffer current = frames;
        byte[] pixels = new byte[current.width() * current.height() * 4];
        if (!current.snapshot(pixels)) throw new IllegalStateException("Unable to capture a complete frame snapshot");
        return io.vlinx.webview.ui.Bitmap.of(current.width(), current.height(), pixels);
    }

    /**
     * Replaces the misspelled word targeted by the active context menu with {@code word}.
     * Must be called after right-clicking a misspelled word. Corresponds to JxBrowser's
     * {@code replaceMisspelledWord(String)}.
     */
    public void replaceMisspelledWord(String word) {
        java.util.Objects.requireNonNull(word, "word");
        awaitSync(spellChecker().replaceMisspelling(word), "replaceMisspelledWord");
    }

    /**
     * Maps a newly allocated shared-memory region reported by the host and closes the previous one.
     *
     * <p>Runs on the callback executor. Because the default executor is single-threaded, responses
     * from sequential resize requests are processed in order. Custom multi-threaded executors do
     * not guarantee ordering across concurrent resizes.
     */
    private void adoptRegion(Message response) {
        requireOk(response);
        var reader = response.reader();
        String region = reader.string();
        int width = reader.i32();
        int height = reader.i32();
        int logicalWidth = reader.i32();
        int logicalHeight = reader.i32();
        int scalePermille = reader.i32();

        // The region identifier must be a plain filename without path separators to prevent mapping arbitrary paths.
        if (region.isBlank() || region.contains("/") || region.contains("\\")
                || region.equals(".") || region.equals("..")) {
            throw new CompletionException(new IOException("Host returned an invalid region identifier: " + region));
        }

        FrameBuffer previous = frames;
        FrameBuffer next;
        try {
            next = FrameBuffer.open(frameDirectory.resolve(region), width, height,
                    logicalWidth, logicalHeight, scalePermille);
        } catch (IOException e) {
            throw new CompletionException(new IOException("Failed to map new frame region: " + region, e));
        }
        frames = next;
        // Close the previous buffer only after swapping so the UI layer never observes an unmapped buffer.
        previous.close();
    }

    /** Returns {@code true} if the host process is alive and {@link #close()} has not been called. */
    public boolean isAlive() {
        return process.isAlive() && !closing.get();
    }

    /** Returns {@code true} if {@link #close()} has been called or the host process has exited. Matches JxBrowser's {@code Closeable.isClosed()}. */
    @Override
    public boolean isClosed() {
        return !isAlive();
    }

    public void addListener(Consumer<BrowserEvent> listener) {
        listeners.add(listener);
    }

    public void removeListener(Consumer<BrowserEvent> listener) {
        listeners.remove(listener);
    }

    /**
     * Subscribes to browser events of the given type. Registering the same event type and observer
     * instance again returns the existing subscription. Callbacks run on the current event dispatch
     * thread; unsubscribing does not wait for in-flight notifications. Closing the browser or host
     * termination automatically clears all subscriptions, and registrations after close receive no events.
     */
    @Override
    public <E extends BrowserEvent> io.vlinx.webview.event.Subscription on(
            Class<E> eventClass, io.vlinx.webview.event.Observer<E> observer) {
        if (io.vlinx.webview.browser.event.BrowserEvent.class.isAssignableFrom(eventClass)) {
            return typedEventSubscriptions.register(eventClass, observer);
        }
        return eventSubscriptions.register(eventClass, observer);
    }

    private final io.vlinx.webview.navigation.Navigation navigation = new io.vlinx.webview.navigation.Navigation(this);

    /** Synchronous JxBrowser-style navigation and history API. */
    public io.vlinx.webview.navigation.Navigation navigation() {
        return navigation;
    }

    /** Sends a navigation command and confirms receipt; use {@link #navigateAndWait} or subscribe to {@link BrowserEvent.LoadFinished} to await load completion. */
    public CompletableFuture<Void> navigate(String url) {
        return send(MessageType.NAVIGATE, new BodyWriter().string(url).toBytes());
    }

    /**
     * Navigates the main frame and asynchronously awaits load completion. Distinct from {@link #navigate}'s
     * command acknowledgement; redirects continue the same wait. Load failures, stops, superseding
     * navigations, browser close, or timeout complete the future exceptionally. Cancelling the future
     * stops the corresponding navigation.
     */
    public CompletableFuture<Void> navigateAndWait(String url) {
        return navigateAndWait(url, java.time.Duration.ofSeconds(45));
    }

    public CompletableFuture<Void> navigateAndWait(String url, java.time.Duration timeout) {
        java.util.Objects.requireNonNull(url, "url");
        java.util.Objects.requireNonNull(timeout, "timeout");
        long timeoutMs = timeout.toMillis();
        if (url.isBlank() || timeoutMs <= 0 || timeoutMs > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("URL must not be blank and navigation timeout must be between 1 ms and 2147483647 ms");
        }
        long token = nextNavigationWait.getAndIncrement();
        byte[] body = new BodyWriter().i64(token).i32((int) timeoutMs).string(url).toBytes();
        return navigationWait(MessageType.NAVIGATE_AND_WAIT, body, token);
    }

    public CompletableFuture<Void> navigateAndWait(LoadUrlParams params) {
        return navigateAndWait(params, java.time.Duration.ofSeconds(45));
    }

    /** Navigates with request parameters and awaits load completion; {@code CefFrame.LoadRequest} same-origin restrictions still apply. */
    public CompletableFuture<Void> navigateAndWait(LoadUrlParams params, java.time.Duration timeout) {
        java.util.Objects.requireNonNull(params, "params");
        java.util.Objects.requireNonNull(timeout, "timeout");
        long timeoutMs = timeout.toMillis();
        if (params.url().isBlank() || timeoutMs <= 0 || timeoutMs > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("URL must not be blank and navigation timeout must be between 1 ms and 2147483647 ms");
        }
        long token = nextNavigationWait.getAndIncrement();
        BodyWriter writer = new BodyWriter().i64(token).i32((int) timeoutMs);
        writeNavigationParams(writer, params);
        return navigationWait(MessageType.NAVIGATE_REQUEST_AND_WAIT, writer.toBytes(), token);
    }

    private CompletableFuture<Void> navigationWait(int type, byte[] body, long token) {
        CompletableFuture<Void> result = channel.request(type, body)
                .thenAccept(Browser::requireOk);
        result.whenComplete((value, error) -> {
            if (result.isCancelled() && !closing.get()) {
                send(MessageType.CANCEL_NAVIGATION_WAIT, new BodyWriter().i64(token).toBytes());
            }
        });
        return result;
    }

    /**
     * Navigates with an HTTP method, extra headers, and an optional upload body (e.g. submitting a POST form)
     * via {@code CefFrame::LoadRequest}. Corresponds to JxBrowser's {@code Navigation.loadUrl(LoadUrlParams)}.
     *
     * <p>Engine constraint: {@code LoadRequest} requires either a blank current page or a target URL
     * sharing the same origin as the current page; otherwise the engine rejects it.
     */
    public CompletableFuture<Void> navigate(LoadUrlParams params) {
        BodyWriter writer = new BodyWriter();
        writeNavigationParams(writer, params);
        return send(MessageType.NAVIGATE_REQUEST, writer.toBytes());
    }

    private static void writeNavigationParams(BodyWriter writer, LoadUrlParams params) {
        List<io.vlinx.webview.net.HttpHeader> headers = params.effectiveHeaders();
        if (headers.size() > 64) throw new IllegalArgumentException("Navigation extra headers must not exceed 64 entries");
        writer.string(params.url()).string(params.method()).i32(headers.size());
        for (io.vlinx.webview.net.HttpHeader header : headers) {
            writer.string(header.name()).string(header.value());
        }
        Optional<byte[]> body = params.body();
        writer.u8(body.isPresent() ? 1 : 0);
        body.ifPresent(writer::bytes);
    }

    /**
     * Opens a native DevTools inspector window (equivalent to pressing F12 in Chrome). Corresponds to
     * JxBrowser's {@code DevTools.show()}. Places the window on a secondary display if one is available.
     * For HTTP/WebSocket remote debugging, see {@link #devToolsInfo()}.
     */
    public CompletableFuture<Void> showDevTools() {
        java.awt.Rectangle target = secondaryScreenBounds();
        String bounds = target == null ? "" : (target.x + 40) + "," + (target.y + 40) + ","
                + Math.min(1100, target.width - 80) + "," + Math.min(800, target.height - 80);
        return browserOp(BrowserOp.SHOW_DEVTOOLS, bounds).thenApply(response -> null);
    }

    public CompletableFuture<Void> closeDevTools() {
        return browserOp(BrowserOp.CLOSE_DEVTOOLS, "").thenApply(response -> null);
    }

    /** Returns whether the native DevTools window is currently open. */
    public CompletableFuture<Boolean> hasDevTools() {
        return browserOp(BrowserOp.HAS_DEVTOOLS, "").thenApply(Results::bool);
    }

    /** Bounds of the first non-primary screen, or the primary screen if none exists, or {@code null} in headless environments. */
    private static java.awt.Rectangle secondaryScreenBounds() {
        try {
            java.awt.GraphicsEnvironment env = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment();
            java.awt.GraphicsDevice main = env.getDefaultScreenDevice();
            for (java.awt.GraphicsDevice device : env.getScreenDevices()) {
                if (device != main) {
                    return device.getDefaultConfiguration().getBounds();
                }
            }
            return main.getDefaultConfiguration().getBounds();
        } catch (RuntimeException | LinkageError e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- Back, forward, and reload

    /**
     * Navigates back one entry. No-op if there is no back history.
     *
     * <p>Check {@link #canGoBack()}, which updates via {@link BrowserEvent.LoadingStateChanged},
     * to determine whether back navigation is available.
     */
    public CompletableFuture<Void> goBack() {
        return send(MessageType.GO_BACK, new byte[0]);
    }

    /** Navigates forward one entry. No-op if there is no forward history. */
    public CompletableFuture<Void> goForward() {
        return send(MessageType.GO_FORWARD, new byte[0]);
    }

    /** Reloads the current page using cached resources when valid. */
    public CompletableFuture<Void> reload() {
        return send(MessageType.RELOAD, new BodyWriter().u8(0).toBytes());
    }

    /** Hard reload bypassing the HTTP cache (equivalent to Shift+Reload). */
    public CompletableFuture<Void> reloadIgnoringCache() {
        return send(MessageType.RELOAD, new BodyWriter().u8(1).toBytes());
    }

    /**
     * Reloads the current page, automatically resubmitting POST data without prompting if the current
     * entry resulted from a POST submission (matching JxBrowser's {@code reload()}). Because CEF's
     * native reload triggers a form-repost prompt that goes unanswered in off-screen mode, POST
     * entries are reloaded via DevTools {@code Page.reload}, which bypasses that check.
     */
    public CompletableFuture<Void> reloadResubmitting(boolean ignoreCache) {
        return currentEntryHasPostData().thenCompose(post -> post
                ? devToolsCall("Page.reload", "{\"ignoreCache\":" + ignoreCache + "}").thenApply(ignored -> (Void) null)
                : ignoreCache ? reloadIgnoringCache() : reload());
    }

    /**
     * Reloads the current page, consulting {@link io.vlinx.webview.browser.callback.BeforeFormRepostCallback}
     * first if the current entry has POST data: reloads on {@code repost()}, and aborts on {@code cancel()},
     * callback exception, or when no callback is registered. Non-POST pages reload normally.
     */
    public CompletableFuture<Void> reloadCheckingRepost(boolean ignoreCache) {
        return currentEntryHasPostData().thenCompose(post -> {
            if (!post) return ignoreCache ? reloadIgnoringCache() : reload();
            var callback = get(io.vlinx.webview.browser.callback.BeforeFormRepostCallback.class).orElse(null);
            if (callback == null) return CompletableFuture.completedFuture(null);
            return browserOp(BrowserOp.REPOST_TEXTS, "").thenApply(response -> {
                Map<String, String> texts = Results.records(response).get(0);
                var action = new io.vlinx.webview.browser.callback.BeforeFormRepostCallback.Action(repost -> {
                    if (repost) reloadResubmitting(ignoreCache).exceptionally(e -> null);
                });
                var params = new io.vlinx.webview.browser.callback.BeforeFormRepostCallback.Params() {
                    @Override public String title() { return texts.getOrDefault("title", ""); }
                    @Override public String message() { return texts.getOrDefault("message", ""); }
                    @Override public String repostActionText() { return texts.getOrDefault("repost", ""); }
                    @Override public String cancelActionText() { return texts.getOrDefault("cancel", ""); }
                };
                callbackThreads.execute(() -> {
                    try {
                        callback.on(params, action);
                    } catch (Throwable error) {
                        if (!action.isClosed()) action.cancel();
                    }
                });
                return null;
            });
        });
    }

    /** Checks whether the current navigation history entry was created by a POST submission. */
    private CompletableFuture<Boolean> currentEntryHasPostData() {
        return navigationEntries().thenApply(entries -> entries.stream()
                .anyMatch(entry -> entry.current() && entry.hasPostData()));
    }

    /** Stops any in-progress page load. */
    public CompletableFuture<Void> stopLoad() {
        return send(MessageType.STOP_LOAD, new byte[0]);
    }

    /** Latest page title, or an empty string if none has been reported yet. */
    public String title() {
        return title;
    }

    /** Latest page URL (after redirects), or an empty string if none has been reported yet. */
    public String url() {
        return url;
    }

    /** Returns {@code true} while a navigation load is in progress. */
    public boolean isLoading() {
        return loading;
    }

    /** Returns {@code true} if backward navigation history is available. */
    public boolean canGoBack() {
        return canGoBack;
    }

    /** Returns {@code true} if forward navigation history is available. */
    public boolean canGoForward() {
        return canGoForward;
    }

    // ---------------------------------------------------------------- Popup overlay

    /**
     * Current popup overlay state (such as expanded {@code <select>} dropdowns).
     *
     * <p><b>UI toolkits must read this on every repaint and composite any visible popup layer
     * on top of the main frame.</b> Painting only the main frame will overwrite open dropdowns
     * whenever the main viewport updates. See {@link PopupLayer}.
     */
    public PopupLayer popup() {
        return popup;
    }

    // ---------------------------------------------------------------- Popup window policy

    /**
     * Configures how window-opening requests from the page are handled. Defaults to navigating
     * in place; see {@link PopupPolicy}.
     *
     * <p>Regardless of policy, requests are reported via {@link BrowserEvent.OpenUrlRequested}.
     */
    public CompletableFuture<Void> setPopupPolicy(PopupPolicy policy) {
        return send(MessageType.SET_POPUP_POLICY, new BodyWriter().u8(policy.code()).toBytes());
    }

    // ---------------------------------------------------------------- Custom schemes

    /**
     * Binds a request handler to a custom URL scheme so requests to {@code <scheme>://...} are
     * routed to {@code handler}.
     *
     * <p><b>The scheme name must first be declared via {@link BrowserOptions.Builder#customScheme(String)}.</b>
     * CEF requires custom schemes to be registered before engine initialization and cannot add new
     * schemes at runtime.
     *
     * <p>Handlers may be bound or replaced before or after page loads; requests arriving before a
     * handler is bound receive a {@code 404} response.
     */
    public void bindScheme(String scheme, SchemeHandler handler) {
        schemeHandlers.put(scheme, handler);
    }

    public void unbindScheme(String scheme) {
        schemeHandlers.remove(scheme);
    }

    /** Declared custom scheme names, including non-HTTP(S) schemes registered via {@code EngineOptions.addScheme}. */
    public List<String> customSchemes() {
        return allCustomSchemes(options);
    }

    /** Deduplicated union of custom schemes from {@code BrowserOptions} and non-HTTP(S) schemes from {@code EngineOptions.addScheme}. */
    static List<String> allCustomSchemes(BrowserOptions options) {
        java.util.LinkedHashSet<String> all = new java.util.LinkedHashSet<>(options.customSchemes());
        for (io.vlinx.webview.net.Scheme scheme : options.engine().schemes().keySet()) {
            if (!scheme.name().equals("http") && !scheme.name().equals("https")) all.add(scheme.name());
        }
        return List.copyOf(all);
    }

    // ---------------------------------------------------------------- Network

    /**
     * Network service: request lifecycle events, interception, and cookies.
     *
     * <p>No network events are pushed by default; call {@link Network#observe} first to subscribe.
     */
    public Network network() {
        return network;
    }

    // ---------------------------------------------------------------- Zoom, find, fullscreen, cache, permissions

    /**
     * Page zoom controls and per-origin zoom levels.
     */
    public Zoom zoom() {
        return zoom;
    }

    /**
     * In-page text search (equivalent to Ctrl+F / Cmd+F).
     */
    public TextFinder textFinder() {
        return textFinder;
    }

    /**
     * Content fullscreen state. In off-screen mode this exposes fullscreen events and an exit entry
     * point without automatically resizing the viewport; see {@link FullScreen}.
     */
    public FullScreen fullScreen() {
        return fullScreen;
    }

    /**
     * HTTP disk/memory cache management.
     */
    public HttpCache httpCache() {
        return httpCache;
    }

    /**
     * Permission handler for camera, microphone, notifications, geolocation, and related requests.
     */
    public Permissions permissions() {
        return permissions;
    }

    // ---------------------------------------------------------------- Downloads and dialogs

    /**
     * File download management: target path selection, progress, pause, resume, and cancellation.
     *
     * <p><b>Install a handler via {@link Downloads#setHandler} before triggering downloads</b>;
     * otherwise CEF cancels downloads by default in off-screen mode.
     */
    public Downloads downloads() {
        return downloads;
    }

    /**
     * JavaScript dialogs: {@code alert}, {@code confirm}, {@code prompt}, and {@code beforeunload}.
     *
     * <p><b>Install a handler via {@link JsDialogs#setHandler}</b> (or register typed dialog callbacks);
     * without a native window in off-screen mode, the engine cannot display dialogs on its own.
     */
    public JsDialogs jsDialogs() {
        return jsDialogs;
    }

    // ---------------------------------------------------------------- JxBrowser-style callbacks

    /** Registered callbacks keyed by callback interface class (at most one per type). */
    private final Map<Class<?>, io.vlinx.webview.browser.callback.BrowserCallback> callbacks = new ConcurrentHashMap<>();
    /** Dedicated thread pool for callbacks so modal UI prompts or user waits never block the event dispatch thread. */
    private final java.util.concurrent.ExecutorService callbackThreads = java.util.concurrent.Executors.newCachedThreadPool(task -> {
        Thread thread = new Thread(task, "vlx-webview-callback");
        thread.setDaemon(true);
        return thread;
    });

    @Override
    public <C extends io.vlinx.webview.browser.callback.BrowserCallback> C set(Class<C> callbackClass, C callback) {
        java.util.Objects.requireNonNull(callbackClass, "callbackClass");
        java.util.Objects.requireNonNull(callback, "callback");
        C previous = callbackClass.cast(callbacks.put(callbackClass, callback));
        callbacksChanged();
        return previous;
    }

    @Override
    public <C extends io.vlinx.webview.browser.callback.BrowserCallback> Optional<C> get(Class<C> callbackClass) {
        java.util.Objects.requireNonNull(callbackClass, "callbackClass");
        return Optional.ofNullable(callbackClass.cast(callbacks.get(callbackClass)));
    }

    @Override
    public <C extends io.vlinx.webview.browser.callback.BrowserCallback> C remove(Class<C> callbackClass) {
        java.util.Objects.requireNonNull(callbackClass, "callbackClass");
        C removed = callbackClass.cast(callbacks.remove(callbackClass));
        callbacksChanged();
        return removed;
    }

    /** Parameters from the most recent context-menu request. */
    private volatile ContextMenuParams lastContextMenuParams;
    /** Default handler registration installed in {@link ContextMenus} while {@code ShowContextMenuCallback} is set. */
    private io.vlinx.webview.callback.HandlerRegistration contextMenuCallbackRegistration;

    private synchronized void contextMenuCallbackChanged() {
        boolean wanted = callbacks.containsKey(io.vlinx.webview.browser.callback.ShowContextMenuCallback.class);
        if (wanted && contextMenuCallbackRegistration == null) {
            contextMenuCallbackRegistration = contextMenu.registerDefaultHandler(this, request -> askShowContextMenu());
        } else if (!wanted && contextMenuCallbackRegistration != null) {
            contextMenuCallbackRegistration.close();
            contextMenuCallbackRegistration = null;
        }
    }

    /** Invokes {@code ShowContextMenuCallback} on a callback thread, closing the menu if it throws without answering. */
    private CompletableFuture<io.vlinx.webview.menu.MenuChoice> askShowContextMenu() {
        var callback = get(io.vlinx.webview.browser.callback.ShowContextMenuCallback.class).orElse(null);
        ContextMenuParams menu = lastContextMenuParams;
        if (callback == null || menu == null) {
            return CompletableFuture.completedFuture(io.vlinx.webview.menu.MenuChoice.cancel());
        }
        CompletableFuture<io.vlinx.webview.menu.MenuChoice> answer = new io.vlinx.webview.protocol.UiAwareFuture<>();
        var action = new io.vlinx.webview.browser.callback.ShowContextMenuCallback.Action(item -> answer.complete(
                item == null ? io.vlinx.webview.menu.MenuChoice.cancel() : io.vlinx.webview.menu.MenuChoice.select(item.commandId())));
        answer.whenComplete((value, error) -> io.vlinx.webview.callback.AsyncCallbackAction.invalidate(action));
        Browser self = this;
        var location = io.vlinx.webview.ui.Point.of(menu.x(), menu.y());
        var mediaType = io.vlinx.webview.media.MediaType.fromCode(menu.mediaType().ordinal());
        var spell = new io.vlinx.webview.menu.SpellCheckMenu() {
            public String misspelledWord() { return menu.misspelledWord(); }
            public List<String> dictionarySuggestions() { return menu.dictionarySuggestions(); }
            // Strip accelerator mnemonics (e.g. "&Add to Dictionary"), collapsing "&&" into a literal "&".
            public String addToDictionaryMenuItemText() { return menu.addToDictionaryMenuItemText().replaceAll("&(.)", "$1"); }
        };
        List<io.vlinx.webview.menu.ContextMenuContentType> contentTypes = contentTypesOf(menu, mediaType);
        var params = new io.vlinx.webview.browser.callback.ShowContextMenuCallback.Params() {
            public Browser browser() { return self; }
            public Optional<io.vlinx.webview.frame.Frame> frame() { return menu.frameOf(); }
            public io.vlinx.webview.ui.Point location() { return location; }
            public io.vlinx.webview.ui.Point locationInFrame() { return location; }
            public String linkUrl() { return menu.linkUrl(); }
            public String linkText() { return menu.linkText(); }
            public String srcUrl() { return menu.sourceUrl(); }
            public String pageUrl() { return menu.pageUrl(); }
            public String frameUrl() { return menu.frameUrl(); }
            public boolean isMainFrame() { return menu.isMainFrame(); }
            public String selectedText() { return menu.selectionText(); }
            public String frameCharset() { return menu.frameCharset(); }
            public io.vlinx.webview.media.MediaType mediaType() { return mediaType; }
            public List<io.vlinx.webview.menu.ContextMenuItem> extensionMenuItems() { return List.of(); }
            public io.vlinx.webview.menu.SpellCheckMenu spellCheckMenu() { return spell; }
            public List<io.vlinx.webview.menu.ContextMenuContentType> contentTypes() { return contentTypes; }
        };
        callbackThreads.execute(() -> {
            try {
                callback.on(params, action);
            } catch (Throwable error) {
                if (!action.isClosed()) action.close();
            }
        });
        return answer;
    }

    /** Derives content categories from CEF context-menu type flags in Chromium {@code ContextMenuContentType} group order. */
    private static List<io.vlinx.webview.menu.ContextMenuContentType> contentTypesOf(
            ContextMenuParams menu, io.vlinx.webview.media.MediaType mediaType) {
        List<io.vlinx.webview.menu.ContextMenuContentType> types = new ArrayList<>();
        int flags = menu.typeFlags();
        if ((flags & ContextMenuParams.TYPE_PAGE) != 0) types.add(io.vlinx.webview.menu.ContextMenuContentType.PAGE);
        // CEF sets TYPE_FRAME whenever frameUrl is non-empty (including the main frame), whereas Chromium's FRAME group applies only to subframes.
        if ((flags & ContextMenuParams.TYPE_FRAME) != 0 && !menu.isMainFrame()) types.add(io.vlinx.webview.menu.ContextMenuContentType.FRAME);
        if ((flags & ContextMenuParams.TYPE_LINK) != 0) types.add(io.vlinx.webview.menu.ContextMenuContentType.LINK);
        switch (mediaType) {
            case IMAGE -> types.add(io.vlinx.webview.menu.ContextMenuContentType.MEDIA_IMAGE);
            case VIDEO -> types.add(io.vlinx.webview.menu.ContextMenuContentType.MEDIA_VIDEO);
            case AUDIO -> types.add(io.vlinx.webview.menu.ContextMenuContentType.MEDIA_AUDIO);
            case CANVAS -> types.add(io.vlinx.webview.menu.ContextMenuContentType.MEDIA_CANVAS);
            case PLUGIN -> types.add(io.vlinx.webview.menu.ContextMenuContentType.MEDIA_PLUGIN);
            case FILE -> types.add(io.vlinx.webview.menu.ContextMenuContentType.MEDIA_FILE);
            default -> { }
        }
        if ((flags & ContextMenuParams.TYPE_EDITABLE) != 0) types.add(io.vlinx.webview.menu.ContextMenuContentType.EDITABLE);
        if ((flags & ContextMenuParams.TYPE_SELECTION) != 0) types.add(io.vlinx.webview.menu.ContextMenuContentType.COPY);
        return List.copyOf(types);
    }

    private void callbacksChanged() {
        popupCallbacksChanged();
        injectCssCallbackChanged();
        contextMenuCallbackChanged();
        awaitInjections(printCallbackChanged(), "print hook script");
        awaitInjections(selectColorCallbackChanged(), "color picker hook script");
        boolean dialogs = callbacks.containsKey(io.vlinx.webview.browser.callback.AlertCallback.class)
                || callbacks.containsKey(io.vlinx.webview.browser.callback.ConfirmCallback.class)
                || callbacks.containsKey(io.vlinx.webview.browser.callback.PromptCallback.class)
                || callbacks.containsKey(io.vlinx.webview.browser.callback.BeforeUnloadCallback.class);
        jsDialogs.setCallbackRouter(this::dialogRoute, dialogs);
        network.tlsCallbacksChanged(callbacks.containsKey(io.vlinx.webview.browser.callback.CertificateErrorCallback.class),
                callbacks.containsKey(io.vlinx.webview.browser.callback.SelectClientCertificateCallback.class));
        fileDialogs.setRouter(this::fileDialogRoute);
        downloads.setRouter(download -> {
            var callback = get(io.vlinx.webview.browser.callback.StartDownloadCallback.class).orElse(null);
            return callback == null ? null : d -> askStartDownload(callback, d);
        }, callbacks.containsKey(io.vlinx.webview.browser.callback.StartDownloadCallback.class)).exceptionally(e -> {
            System.err.println("[vlx-webview] Failed to deliver download callback configuration: " + e);
            return null;
        });
    }

    /** Installs or removes the {@code window.print} hook script when {@code PrintCallback} changes, updating the current page immediately. */
    private synchronized CompletableFuture<Void> printCallbackChanged() {
        boolean wanted = callbacks.containsKey(io.vlinx.webview.browser.callback.PrintCallback.class);
        if (wanted == (printHookJs != null)) return null;
        if (wanted) {
            String object = "\"" + options.jsObjectName().replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
            printHookJs = "(function(){if(window.__vlxOriginalPrint)return;var original=window.print;"
                    + "Object.defineProperty(window,'__vlxOriginalPrint',{value:function(){return original.call(window);}});"
                    + "window.print=function(){window[" + object + "]['\\u0000print']();};})();";
            executeJavaScript(printHookJs).exceptionally(e -> null);
        } else {
            printHookJs = null;
        }
        return sendInjections();
    }

    /**
     * Installs or removes the {@code <input type="color">} interception script when {@code SelectColorCallback}
     * changes, updating the current page immediately.
     *
     * <p>In off-screen mode, clicking a color input opens Chromium's internal popup swatch without going through
     * an interceptable native callback. The injected script intercepts clicks in the capture phase as well as
     * {@code showPicker()}, delegates to Java, updates the value and dispatches {@code input}/{@code change}
     * events when a color is chosen, or invokes the original {@code showPicker()} if the engine dialog is requested.
     */
    private synchronized CompletableFuture<Void> selectColorCallbackChanged() {
        boolean wanted = callbacks.containsKey(io.vlinx.webview.browser.callback.SelectColorCallback.class);
        if (wanted == (colorHookJs != null)) return null;
        if (wanted) {
            String object = "\"" + options.jsObjectName().replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
            colorHookJs = "(function(){if(window.__vlxColorHook)return;Object.defineProperty(window,'__vlxColorHook',{value:1});"
                    + "var picker=HTMLInputElement.prototype.showPicker;"
                    + "function ask(input){window[" + object + "]['\\u0000selectColor'](input.value).then(function(r){"
                    + "if(r==='dialog'){picker.call(input);}else if(r){input.value=r;"
                    + "input.dispatchEvent(new Event('input',{bubbles:true}));input.dispatchEvent(new Event('change',{bubbles:true}));}"
                    + "},function(){});}"
                    + "document.addEventListener('click',function(e){var t=e.target;"
                    + "if(t&&t.tagName==='INPUT'&&t.type==='color'&&!t.disabled){e.preventDefault();ask(t);}},true);"
                    + "HTMLInputElement.prototype.showPicker=function(){if(this.type==='color'){ask(this);return;}"
                    + "return picker.apply(this,arguments);};})();";
            executeJavaScript(colorHookJs).exceptionally(e -> null);
        } else {
            colorHookJs = null;
        }
        return sendInjections();
    }

    /**
     * Handles a color picker request from the page by consulting {@code SelectColorCallback} on a callback thread.
     * Completes with {@code "#rrggbb"} when a color is selected, {@code null} on cancel, or {@code "dialog"} to
     * fall back to the engine's built-in picker.
     */
    private Object onSelectColor(List<Object> arguments) {
        var callback = get(io.vlinx.webview.browser.callback.SelectColorCallback.class).orElse(null);
        if (callback == null) return "dialog";
        String value = arguments.isEmpty() || arguments.get(0) == null ? "#000000" : String.valueOf(arguments.get(0));
        io.vlinx.webview.ui.Color current = parseHexColor(value);
        CompletableFuture<Object> answer = new io.vlinx.webview.protocol.UiAwareFuture<>();
        var action = new io.vlinx.webview.browser.callback.SelectColorCallback.Action(response -> {
            if (response.dialog()) answer.complete("dialog");
            else answer.complete(response.color() == null ? null : response.color().toHexRGB());
        });
        var params = (io.vlinx.webview.browser.callback.SelectColorCallback.Params) () -> current;
        callbackThreads.execute(() -> {
            try {
                callback.on(params, action);
            } catch (Throwable error) {
                if (!action.isClosed()) action.cancel();
            }
        });
        return answer;
    }

    /** Parses a {@code #rrggbb} color input value, falling back to opaque black if malformed. */
    private static io.vlinx.webview.ui.Color parseHexColor(String value) {
        if (value.length() == 7 && value.charAt(0) == '#') {
            try {
                return io.vlinx.webview.ui.Color.ofArgb(0xFF000000 | Integer.parseInt(value.substring(1), 16));
            } catch (NumberFormatException ignored) {
                // Fall back to black.
            }
        }
        return io.vlinx.webview.ui.Color.ofArgb(0xFF000000);
    }

    /** Handles {@code window.print()} by consulting {@code PrintCallback} on a callback thread (cancelling on uncaught exception, or falling back to native print if unset). */
    private Object onPagePrint(List<Object> arguments) {
        var callback = get(io.vlinx.webview.browser.callback.PrintCallback.class).orElse(null);
        if (callback == null) {
            originalPrint();
            return null;
        }
        var action = new io.vlinx.webview.browser.callback.PrintCallback.Action(choice -> {
            switch (choice) {
                case PRINT -> askPrintHtml();
                case SHOW_PRINT_PREVIEW -> originalPrint();
                case CANCEL -> { }
            }
        });
        var params = new io.vlinx.webview.browser.callback.PrintCallback.Params() { };
        callbackThreads.execute(() -> {
            try {
                callback.on(params, action);
            } catch (Throwable error) {
                if (!action.isClosed()) action.cancel();
            }
        });
        return null;
    }

    /** Invokes the engine's original {@code window.print()} (no visible dialog in off-screen mode). */
    private void originalPrint() {
        executeJavaScript("window.__vlxOriginalPrint && window.__vlxOriginalPrint()").exceptionally(e -> null);
    }

    /** Consults {@code PrintHtmlCallback} on a callback thread to select a printer; cancels if unset or if an exception is thrown before responding. */
    private void askPrintHtml() {
        var callback = get(io.vlinx.webview.browser.callback.PrintHtmlCallback.class).orElse(null);
        if (callback == null) return;
        var available = printers.htmlPrinters();
        var action = new io.vlinx.webview.browser.callback.PrintHtmlCallback.Action(printer -> {
            if (printer == null) return;
            try {
                printers.start(printer).exceptionally(e -> {
                    System.err.println("[vlx-webview] Print failed: " + e);
                    return null;
                });
            } catch (IllegalArgumentException e) {
                System.err.println("[vlx-webview] Printer does not belong to this request: " + printer);
            }
        });
        var params = (io.vlinx.webview.browser.callback.PrintHtmlCallback.Params) () -> available;
        callbackThreads.execute(() -> {
            try {
                callback.on(params, action);
            } catch (Throwable error) {
                if (!action.isClosed()) action.cancel();
            }
        });
    }

    /** Consults {@code StartDownloadCallback} on a callback thread, cancelling if it throws before responding. */
    private CompletableFuture<io.vlinx.webview.download.DownloadDecision> askStartDownload(
            io.vlinx.webview.browser.callback.StartDownloadCallback callback, io.vlinx.webview.download.Download download) {
        CompletableFuture<io.vlinx.webview.download.DownloadDecision> answer = new io.vlinx.webview.protocol.UiAwareFuture<>();
        var action = new io.vlinx.webview.browser.callback.StartDownloadCallback.Action(answer::complete);
        answer.whenComplete((value, error) -> io.vlinx.webview.callback.AsyncCallbackAction.invalidate(action));
        var params = new io.vlinx.webview.browser.callback.StartDownloadCallback.Params() {
            public io.vlinx.webview.download.Download download() { return download; }
            public Optional<io.vlinx.webview.frame.Frame> frame() { return download.frame(); }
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

    /** Routes file dialog requests to the matching typed callback if registered, or returns {@code null} to fall back to UI defaults / manual completion. */
    private java.util.function.Function<FileDialogRequest, CompletableFuture<List<java.nio.file.Path>>> fileDialogRoute(
            FileDialogRequest request) {
        List<String> extensions = request.filters().stream()
                .flatMap(filter -> filter.extensionList().stream()).distinct().toList();
        String description = request.filters().stream().map(FileDialogRequest.Filter::description)
                .filter(text -> !text.isBlank()).distinct().collect(java.util.stream.Collectors.joining(", "));
        java.nio.file.Path defaultPath = request.defaultPath().isEmpty() ? null : java.nio.file.Path.of(request.defaultPath());
        // Chromium provides a directory path for open modes, and "directory/filename" for save mode.
        String directory = defaultPath == null ? "" : request.mode() == FileDialogRequest.Mode.SAVE
                ? (defaultPath.getParent() == null ? "" : defaultPath.getParent().toString()) : defaultPath.toString();
        return switch (request.mode()) {
            case OPEN -> {
                var callback = get(io.vlinx.webview.browser.callback.OpenFileCallback.class).orElse(null);
                yield callback == null ? null : r -> runFileCallback(io.vlinx.webview.browser.callback.OpenFileCallback.Action::new,
                        action -> callback.on(new io.vlinx.webview.browser.callback.OpenFileCallback.Params() {
                            public String suggestedDirectory() { return directory; }
                            public List<String> acceptableExtensions() { return extensions; }
                            public String filterDescription() { return description; }
                            public boolean acceptAll() { return true; }
                        }, action), io.vlinx.webview.browser.callback.OpenFileCallback.Action::cancel);
            }
            case OPEN_MULTIPLE -> {
                var callback = get(io.vlinx.webview.browser.callback.OpenFilesCallback.class).orElse(null);
                yield callback == null ? null : r -> runFileCallback(io.vlinx.webview.browser.callback.OpenFilesCallback.Action::new,
                        action -> callback.on(new io.vlinx.webview.browser.callback.OpenFilesCallback.Params() {
                            public List<String> acceptableExtensions() { return extensions; }
                            public String filterDescription() { return description; }
                        }, action), io.vlinx.webview.browser.callback.OpenFilesCallback.Action::cancel);
            }
            case OPEN_FOLDER -> {
                var callback = get(io.vlinx.webview.browser.callback.OpenFolderCallback.class).orElse(null);
                yield callback == null ? null : r -> runFileCallback(io.vlinx.webview.browser.callback.OpenFolderCallback.Action::new,
                        action -> callback.on(new io.vlinx.webview.browser.callback.OpenFolderCallback.Params() {
                            public String suggestedDirectory() { return directory; }
                        }, action), io.vlinx.webview.browser.callback.OpenFolderCallback.Action::cancel);
            }
            case SAVE -> {
                var callback = get(io.vlinx.webview.browser.callback.SaveFileCallback.class).orElse(null);
                String fileName = defaultPath == null || defaultPath.getFileName() == null ? "" : defaultPath.getFileName().toString();
                yield callback == null ? null : r -> runFileCallback(io.vlinx.webview.browser.callback.SaveFileCallback.Action::new,
                        action -> callback.on(new io.vlinx.webview.browser.callback.SaveFileCallback.Params() {
                            public String suggestedFileName() { return fileName; }
                            public String suggestedDirectory() { return directory; }
                            public List<String> acceptableExtensions() { return extensions; }
                            public String filterDescription() { return description; }
                            public boolean acceptAll() { return true; }
                        }, action), io.vlinx.webview.browser.callback.SaveFileCallback.Action::cancel);
            }
        };
    }

    /** Executes a file-selection callback on a callback thread, invoking {@code onError} on uncaught exception and invalidating the action upon completion. */
    private <A extends io.vlinx.webview.callback.AsyncCallbackAction<List<java.nio.file.Path>>>
    CompletableFuture<List<java.nio.file.Path>> runFileCallback(
            java.util.function.Function<java.util.function.Consumer<List<java.nio.file.Path>>, A> actionFactory,
            java.util.function.Consumer<A> invoke, java.util.function.Consumer<A> onError) {
        CompletableFuture<List<java.nio.file.Path>> answer = new io.vlinx.webview.protocol.UiAwareFuture<>();
        A action = actionFactory.apply(answer::complete);
        answer.whenComplete((value, error) -> io.vlinx.webview.callback.AsyncCallbackAction.invalidate(action));
        callbackThreads.execute(() -> {
            try {
                invoke.accept(action);
            } catch (Throwable error) {
                if (!action.isClosed()) onError.accept(action);
            }
        });
        return answer;
    }

    /** Routes JS dialog requests to the matching typed callback if registered, or returns {@code null} to fall back to UI defaults. */
    private java.util.function.Function<io.vlinx.webview.dialog.JsDialogRequest,
            CompletableFuture<io.vlinx.webview.dialog.JsDialogResponse>> dialogRoute(io.vlinx.webview.dialog.JsDialogRequest request) {
        return switch (request.type()) {
            case ALERT -> {
                var callback = get(io.vlinx.webview.browser.callback.AlertCallback.class).orElse(null);
                yield callback == null ? null : r -> runDialog(io.vlinx.webview.browser.callback.AlertCallback.Action::new,
                        action -> callback.on(new io.vlinx.webview.browser.callback.AlertCallback.Params() {
                            public String title() { return dialogTitle(r.url()); }
                            public String message() { return r.message(); }
                            public String okActionText() { return "OK"; }
                            public String url() { return r.url(); }
                        }, action), io.vlinx.webview.browser.callback.AlertCallback.Action::ok);
            }
            case CONFIRM -> {
                var callback = get(io.vlinx.webview.browser.callback.ConfirmCallback.class).orElse(null);
                yield callback == null ? null : r -> runDialog(io.vlinx.webview.browser.callback.ConfirmCallback.Action::new,
                        action -> callback.on(new io.vlinx.webview.browser.callback.ConfirmCallback.Params() {
                            public String title() { return dialogTitle(r.url()); }
                            public String message() { return r.message(); }
                            public String okActionText() { return "OK"; }
                            public String cancelActionText() { return "Cancel"; }
                            public String url() { return r.url(); }
                        }, action), io.vlinx.webview.browser.callback.ConfirmCallback.Action::cancel);
            }
            case PROMPT -> {
                var callback = get(io.vlinx.webview.browser.callback.PromptCallback.class).orElse(null);
                yield callback == null ? null : r -> runDialog(io.vlinx.webview.browser.callback.PromptCallback.Action::new,
                        action -> callback.on(new io.vlinx.webview.browser.callback.PromptCallback.Params() {
                            public String title() { return dialogTitle(r.url()); }
                            public String message() { return r.message(); }
                            public String text() { return r.defaultText(); }
                            public String okActionText() { return "OK"; }
                            public String cancelActionText() { return "Cancel"; }
                            public String url() { return r.url(); }
                        }, action), io.vlinx.webview.browser.callback.PromptCallback.Action::cancel);
            }
            case BEFORE_UNLOAD -> {
                var callback = get(io.vlinx.webview.browser.callback.BeforeUnloadCallback.class).orElse(null);
                yield callback == null ? null : r -> runDialog(io.vlinx.webview.browser.callback.BeforeUnloadCallback.Action::new,
                        action -> callback.on(new io.vlinx.webview.browser.callback.BeforeUnloadCallback.Params() {
                            public String title() { return r.reload() ? "Reload site?" : "Leave site?"; }
                            public String message() {
                                return r.message() == null || r.message().isBlank()
                                        ? "Changes you made may not be saved." : r.message();
                            }
                            public String stayActionText() { return "Cancel"; }
                            public String leaveActionText() { return r.reload() ? "Reload" : "Leave"; }
                            public boolean isReload() { return r.reload(); }
                        }, action), io.vlinx.webview.browser.callback.BeforeUnloadCallback.Action::leave);
            }
        };
    }

    /**
     * Executes a dialog callback on a callback thread. If the callback throws before responding,
     * falls back to {@code onError} (matching JxBrowser); once the request is cancelled or times out,
     * the action is invalidated and subsequent responses throw {@link IllegalStateException}.
     */
    private <A extends io.vlinx.webview.callback.AsyncCallbackAction<io.vlinx.webview.dialog.JsDialogResponse>>
    CompletableFuture<io.vlinx.webview.dialog.JsDialogResponse> runDialog(
            java.util.function.Function<java.util.function.Consumer<io.vlinx.webview.dialog.JsDialogResponse>, A> actionFactory,
            java.util.function.Consumer<A> invoke, java.util.function.Consumer<A> onError) {
        CompletableFuture<io.vlinx.webview.dialog.JsDialogResponse> answer = new io.vlinx.webview.protocol.UiAwareFuture<>();
        A action = actionFactory.apply(answer::complete);
        answer.whenComplete((value, error) -> io.vlinx.webview.callback.AsyncCallbackAction.invalidate(action));
        callbackThreads.execute(() -> {
            try {
                invoke.accept(action);
            } catch (Throwable error) {
                if (!action.isClosed()) onError.accept(action);
            }
        });
        return answer;
    }

    /** Consults {@code OpenExternalAppCallback} on a callback thread if registered; launches via the OS on {@code open()} and cancels on uncaught exception. */
    private void askOpenExternalApp(String url, String title, String message, String openText, String cancelText) {
        var callback = get(io.vlinx.webview.browser.callback.OpenExternalAppCallback.class).orElse(null);
        if (callback == null) return;
        var action = new io.vlinx.webview.browser.callback.OpenExternalAppCallback.Action(open -> {
            if (open && isAlive()) {
                openExternalApp(url).exceptionally(e -> {
                    System.err.println("[vlx-webview] Failed to open external application: " + e);
                    return null;
                });
            }
        });
        var params = new io.vlinx.webview.browser.callback.OpenExternalAppCallback.Params() {
            public String title() { return title; }
            public String message() { return message; }
            public String openActionText() { return openText; }
            public String cancelActionText() { return cancelText; }
            public String url() { return url; }
        };
        callbackThreads.execute(() -> {
            try {
                callback.on(params, action);
            } catch (Throwable error) {
                if (!action.isClosed()) action.cancel();
            }
        });
    }

    /** Formats a Chromium-style dialog title: {@code "<host>[:<port>] says"} for HTTP(S) URLs, or {@code "This page says"} otherwise. */
    private static String dialogTitle(String url) {
        try {
            java.net.URI uri = java.net.URI.create(url == null ? "" : url);
            String scheme = uri.getScheme();
            if (("http".equals(scheme) || "https".equals(scheme)) && uri.getHost() != null) {
                boolean defaultPort = uri.getPort() == -1 || ("http".equals(scheme) && uri.getPort() == 80)
                        || ("https".equals(scheme) && uri.getPort() == 443);
                return (defaultPort ? uri.getHost() : uri.getHost() + ":" + uri.getPort()) + " says";
            }
        } catch (IllegalArgumentException ignored) {
            // Fall back to generic title for malformed URLs.
        }
        return "This page says";
    }

    /**
     * HTTP authentication credentials cached by Chromium. Corresponds to JxBrowser's {@code HttpAuthCache}.
     *
     * <p>Distinct from {@link #httpCache()}, which stores cached HTTP response resources rather than credentials.
     */
    public HttpAuthCache httpAuthCache() {
        return httpAuthCache;
    }

    // ---------------------------------------------------------------- Miscellaneous

    /**
     * Queries CEF and Chromium version strings from the host process. Corresponds to JxBrowser's
     * {@code VersionInfo} (returned asynchronously because the engine runs out-of-process).
     */
    public CompletableFuture<VersionInfo> versionInfo() {
        return browserOp(BrowserOp.VERSION, "").thenApply(response -> {
            var records = Results.records(response);
            if (records.isEmpty()) {
                return new VersionInfo("", "");
            }
            var record = records.get(0);
            return new VersionInfo(record.getOrDefault("cef", ""),
                    record.getOrDefault("chromium", ""));
        });
    }

    /**
     * Initiates a download for {@code url}, equivalent to clicking a download link in the page.
     * Corresponds to JxBrowser's {@code Browser.downloadUrl(String)}.
     *
     * <p><b>Install a download handler first</b> ({@link Downloads#setHandler} or {@code StartDownloadCallback});
     * otherwise the download is cancelled by default in off-screen mode.
     */
    public void downloadUrl(String url) {
        awaitSync(downloadUrlAsync(url), "downloadUrl");
    }

    /** Asynchronous variant of {@link #downloadUrl(String)}. */
    public CompletableFuture<Void> downloadUrlAsync(String url) {
        return browserOp(BrowserOp.DOWNLOAD_URL, url).thenApply(response -> null);
    }

    /**
     * Downloads and returns the current page's favicon. Corresponds to JxBrowser's {@code Browser.favicon()}.
     *
     * <p>Returns an empty {@code 0x0} bitmap ({@link io.vlinx.webview.ui.Bitmap#width()} is {@code 0})
     * if the page declares no favicon, the icon fails to download, or loading has not finished.
     * Favicon URL updates are reported via {@link BrowserEvent.FaviconChanged}.
     *
     * <p><b>Each call fetches the icon via the browser's HTTP cache</b> without caching the decoded bitmap on the Java side.
     */
    public io.vlinx.webview.ui.Bitmap favicon() {
        return awaitSync(faviconAsync(), "favicon");
    }

    /** Asynchronous variant of {@link #favicon()}. */
    public CompletableFuture<io.vlinx.webview.ui.Bitmap> faviconAsync() {
        return browserOp(BrowserOp.FAVICON, "").thenApply(response -> {
            var reader = response.reader();
            int width = reader.i32();
            int height = reader.i32();
            byte[] pixels = reader.bytes();
            return io.vlinx.webview.ui.Bitmap.of(width, height, pixels);
        });
    }

    /**
     * Returns navigation history entries ordered from oldest to newest. Consolidates JxBrowser's
     * {@code Navigation.entryCount()}, {@code entryAtIndex(int)}, and {@code currentEntryIndex()}
     * into a single snapshot query.
     *
     * <p>Note: {@code CefBrowser} exposes {@link #goBack()} and {@link #goForward()} rather than
     * direct random-access index jumps (index navigation is emulated via DevTools in {@code Navigation}).
     */
    public CompletableFuture<List<NavigationEntry>> navigationEntries() {
        return browserOp(BrowserOp.NAVIGATION_ENTRIES, "").thenApply(response -> {
            List<NavigationEntry> entries = new ArrayList<>();
            for (var record : Results.records(response)) {
                entries.add(new NavigationEntry(
                        Integer.parseInt(record.getOrDefault("index", "0")),
                        "1".equals(record.get("current")),
                        record.getOrDefault("url", ""),
                        record.getOrDefault("originalUrl", ""),
                        record.getOrDefault("title", ""),
                        Integer.parseInt(record.getOrDefault("httpStatus", "0")),
                        io.vlinx.webview.time.Timestamp.fromMicros(
                                Math.max(0L, Long.parseLong(record.getOrDefault("completedMicros", "0")))),
                        "0".equals(record.getOrDefault("httpStatus", "0"))
                                && errorPageUrls.contains(record.getOrDefault("url", "")),
                        "1".equals(record.get("hasPostData"))));
            }
            return List.copyOf(entries);
        });
    }

    /**
     * Probes sandbox enforcement inside the current main frame's render process: queries whether
     * the process is sandboxed and asks it to attempt reading the first byte of {@code file}.
     * Intended for diagnostics (no JxBrowser counterpart).
     *
     * <p>When the sandbox is enabled, the render process cannot read files in user directories and
     * {@code fileReadable} is {@code false}; when {@link EngineOptions.Builder#disableSandbox()} is
     * configured, reading succeeds. Only readability is reported, never file contents.
     *
     * <p>If no render process has been created yet or the main frame switches render processes
     * mid-probe, the returned future may not complete; callers should apply a timeout.
     */
    public CompletableFuture<SandboxProbe> probeSandbox(java.nio.file.Path file) {
        String path = file.toAbsolutePath().toString();
        return browserOp(BrowserOp.SANDBOX_PROBE, path).thenApply(response -> {
            var records = Results.records(response);
            if (records.isEmpty()) {
                throw new CompletionException(new IOException("Host did not return sandbox probe result"));
            }
            var record = records.get(0);
            SandboxProbe.State state = switch (record.getOrDefault("sandboxed", "")) {
                case "1" -> SandboxProbe.State.SANDBOXED;
                case "0" -> SandboxProbe.State.NOT_SANDBOXED;
                default -> SandboxProbe.State.UNKNOWN;
            };
            return new SandboxProbe(Long.parseLong(record.getOrDefault("pid", "0")), state,
                    "1".equals(record.get("readable")), record.getOrDefault("detail", ""));
        });
    }

    /** Sub-operation codes matching {@code BrowserOp} in {@code browser_ops.h} on the host. */
    private enum BrowserOp {
        VERSION, DOWNLOAD_URL, CLOSE_WITH_BEFORE_UNLOAD, CLEAR_HTTP_AUTH,
        NAVIGATION_ENTRIES, FAVICON,
        /** Sent directly by ordinal from {@link Network} preference helpers. */
        PREF_GET, PREF_SET,
        FOCUSED_FRAME, ALL_FRAMES, OPEN_EXTERNAL, SHOW_DEVTOOLS, CLOSE_DEVTOOLS, HAS_DEVTOOLS,
        SANDBOX_PROBE, SET_HIDDEN, REPOST_TEXTS
    }

    /**
     * Notifies the engine whether the UI component displaying this browser is hidden or visible.
     * <b>Internal use</b>, called by UI view components on visibility changes. When hidden, the
     * engine suspends rendering and sets {@code document.visibilityState} to {@code "hidden"}.
     */
    public CompletableFuture<Void> setHidden(boolean hidden) {
        return browserOp(BrowserOp.SET_HIDDEN, hidden ? "1" : "0").thenApply(response -> null);
    }

    private CompletableFuture<Message> browserOp(BrowserOp op, String argument) {
        byte[] body = new BodyWriter().i32(op.ordinal()).string(argument).toBytes();
        return channel.request(MessageType.BROWSER_OP, body).thenApply(response -> {
            if (response.type() == MessageType.ERROR) {
                throw new CompletionException(
                        new IOException("Host error: " + response.reader().string()));
            }
            return response;
        });
    }

    /**
     * Per-browser settings. Corresponds to JxBrowser's {@code Browser.settings()}.
     *
     * <p>Exposes both startup settings ({@code javaScriptEnabled()}, etc.) and mutable JxBrowser-style
     * runtime controls ({@code enableJavaScript()}, {@code defaultFontSize(...)}, etc.). Settings
     * fixed at creation time via {@link BrowserOptions} take precedence when immutable in CEF.
     */
    public BrowserSettings settings() {
        BrowserSettings bound = liveSettings;
        if (bound == null) {
            synchronized (this) {
                if (liveSettings == null) liveSettings = new BrowserSettings(settings, this);
                bound = liveSettings;
            }
        }
        return bound;
    }

    private volatile BrowserSettings liveSettings;

    /**
     * Screen and window capture control for {@code getDisplayMedia} requests.
     *
     * <p>Requires macOS Screen Recording permission on macOS; see {@link ScreenCapture} for
     * distinguishing permission denial from lack of support.
     */
    public ScreenCapture screenCapture() {
        return screenCapture;
    }

    /**
     * Printing service for exporting to PDF or printing via system printers.
     *
     * <p>See {@link PrintDevices} for details on off-screen print preview limitations.
     */
    public PrintDevices printers() {
        return printers;
    }

    // ---------------------------------------------------------------- Audio, media devices, casting, PDF viewer

    /**
     * Page audio controls: mute state and audio playback detection.
     *
     * <p>See {@link Audio} for the overhead of enabling audio playback monitoring.
     */
    public Audio audio() {
        return audio;
    }

    /**
     * Enumerates available cameras and microphones from the page context; see {@link MediaDevices} for constraints.
     */
    public MediaDevices mediaDevices() {
        return mediaDevices;
    }

    /** Media casting: sink discovery and presentation sessions. Corresponds to JxBrowser's {@code Profile.mediaCasting()}. */
    public io.vlinx.webview.cast.MediaCasting mediaCasting() {
        return mediaCasting;
    }

    private io.vlinx.webview.cast.MediaCasting mediaCasting;

    /**
     * Built-in PDF viewer toggle. Disabling the viewer causes PDF navigations to trigger downloads instead.
     */
    public PdfViewer pdfViewer() {
        return pdfViewer;
    }

    /**
     * Context menu model service providing <b>engine-suggested menu items</b> (localized labels and
     * executable command IDs). Disabled by default; call {@link ContextMenus#provideModel(boolean)} to enable.
     *
     * <p>If you only need hit-test metadata for right-clicks without the engine menu model, subscribe
     * to {@link BrowserEvent.ContextMenuRequested}, which is always emitted.
     */
    public ContextMenus contextMenu() {
        return contextMenu;
    }

    // ------------------------------------------- Spell checker, autofill, Chrome extensions

    /**
     * Spell checker configuration: enable/disable, languages, and custom dictionary words.
     *
     * <p>Misspelled words and suggestions are delivered in context-menu parameters; see
     * {@link ContextMenuParams#misspelledWord()}.
     */
    public SpellChecker spellChecker() {
        return spellChecker;
    }

    /**
     * Autofill address/contact profiles (name, email, phone, address).
     *
     * <p>Ensure autofill is {@link #setAutofillEnabled(boolean) enabled} for saved profiles to suggest in forms.
     */
    public UserDataProfiles userDataProfiles() {
        return userDataProfiles;
    }

    /**
     * Locally stored credit card entries for form autofill.
     */
    public CreditCards creditCards() {
        return creditCards;
    }

    /**
     * Saved login credentials store. Queries return origin URLs and usernames only, never plaintext passwords.
     */
    public PasswordStore passwordStore() {
        return passwordStore;
    }

    /**
     * Chrome extension management: install, uninstall, and list extensions. See {@link Extensions} for UI scope.
     */
    public Extensions extensions() {
        return extensions;
    }

    /**
     * Form autofill suggestion popup handling. Not intercepted by default; see {@link AutofillSuggestions}.
     */
    public AutofillSuggestions autofillSuggestions() {
        return autofillSuggestions;
    }

    /**
     * Returns whether form autofill is enabled. When disabled, no suggestions are offered on forms,
     * though stored profiles remain intact.
     */
    public CompletableFuture<Boolean> autofillEnabled() {
        return channel.request(MessageType.AUTOFILL, new BodyWriter().u8(13).toBytes())
                .thenApply(Results::bool);
    }

    /**
     * Enables or disables form autofill (controls both address profiles and credit cards).
     */
    public CompletableFuture<Void> setAutofillEnabled(boolean enabled) {
        return channel.request(MessageType.AUTOFILL,
                        new BodyWriter().u8(14).u8(enabled ? 1 : 0).toBytes())
                .thenAccept(Results::ok);
    }

    // ---------------------------------------------------------------- File dialogs

    /**
     * Completes an active file-dialog request. An empty list cancels the dialog; each request may
     * be completed only once. Relative paths are resolved to absolute local paths before sending to the host.
     */
    public CompletableFuture<Void> completeFileDialog(long dialogId, List<Path> paths) {
        return fileDialogs.complete(dialogId, paths);
    }

    /**
     * Sets the application's asynchronous file-dialog handler; passing {@code null} removes it and
     * restores any registered UI toolkit default handler. Invoked on the event executor: the handler
     * must return a {@link CompletionStage} promptly and dispatch any blocking UI work to the toolkit
     * thread. The returned future confirms host configuration only, without waiting for user selection.
     */
    public CompletableFuture<Void> setAsyncFileDialogHandler(java.util.function.Function<FileDialogRequest,
            ? extends CompletionStage<List<Path>>> handler) {
        return fileDialogs.setHandler(handler);
    }

    /** Registers a revocable UI-toolkit default file-dialog handler. Explicit application handlers take precedence; {@code owner} is compared by identity. */
    public io.vlinx.webview.callback.HandlerRegistration registerDefaultFileDialogHandler(Object owner,
            java.util.function.Function<FileDialogRequest, ? extends CompletionStage<List<Path>>> handler) {
        return fileDialogs.registerDefault(owner, handler);
    }

    /** Configures the host timeout for subsequent file-dialog requests. Already-active requests retain their original timeout. */
    public CompletableFuture<Void> setFileDialogHandlerTimeout(Duration timeout) {
        return fileDialogs.setTimeout(timeout);
    }

    // ---------------------------------------------------------------- Drag and drop

    /**
     * Notifies the browser that files have been dragged into the viewport from the OS.
     *
     * <p>Supports <b>external OS file drags into the page</b> (dragging out of the page to the OS is not modeled here).
     *
     * <p>Must initiate the four-step sequence ({@code dragEnter} -> {@link #dragOver} ->
     * {@link #dragDrop} or {@link #dragLeave}); omitting {@code dragEnter} causes subsequent
     * {@code dragOver} and {@code dragDrop} calls to be ignored by the engine.
     *
     * @param files             dragged file paths
     * @param x                 pointer X in logical pixels relative to the viewport top-left
     * @param y                 pointer Y in logical pixels relative to the viewport top-left
     * @param modifiers         modifier bitmask; see {@link EventModifiers}
     * @param allowedOperations bitmask of allowed drop operations; see {@link DragOperations}
     */
    public CompletableFuture<Void> dragEnter(List<java.nio.file.Path> files,
                                             int x,
                                             int y,
                                             int modifiers,
                                             int allowedOperations) {
        BodyWriter writer = new BodyWriter()
                .i32(x).i32(y).i32(modifiers).i32(allowedOperations).i32(files.size());
        for (java.nio.file.Path file : files) {
            java.nio.file.Path name = file.getFileName();
            writer.string(file.toAbsolutePath().toString())
                    .string(name == null ? "" : name.toString());
        }
        return send(MessageType.DRAG_ENTER, writer.toBytes());
    }

    /** Updates pointer coordinates during an active drag over the viewport. */
    public CompletableFuture<Void> dragOver(int x, int y, int modifiers, int allowedOperations) {
        return send(MessageType.DRAG_OVER, new BodyWriter()
                .i32(x).i32(y).i32(modifiers).i32(allowedOperations).toBytes());
    }

    /** Notifies the browser that the active drag has left the viewport without dropping. */
    public CompletableFuture<Void> dragLeave() {
        return send(MessageType.DRAG_LEAVE, new byte[0]);
    }

    /** Completes the drag by dropping at the given viewport coordinates. */
    public CompletableFuture<Void> dragDrop(int x, int y, int modifiers) {
        return send(MessageType.DRAG_DROP,
                new BodyWriter().i32(x).i32(y).i32(modifiers).toBytes());
    }

    // The send* methods below forward input from UI components; registered input callbacks (io.vlinx.webview.browser.callback.input.*) are consulted first and can suppress delivery.

    public CompletableFuture<Void> sendMouseMove(int x, int y, int modifiers) {
        if (inputSuppressed(io.vlinx.webview.browser.callback.input.MoveMouseCallback.class, () -> (io.vlinx.webview.browser.callback.input.MoveMouseCallback.Params) () ->
                io.vlinx.webview.ui.event.MouseMoved.newBuilder(io.vlinx.webview.ui.Point.of(x, y)).keyModifiers(keyModifiersOf(modifiers))
                        .mouseModifiers(mouseModifiersOf(modifiers)).build())) return SUPPRESSED_INPUT;
        return sendMouse(0, x, y, MouseButton.LEFT, 0, modifiers, 0, 0);
    }

    public CompletableFuture<Void> sendMousePress(int x, int y, MouseButton button, int clickCount, int modifiers) {
        if (inputSuppressed(io.vlinx.webview.browser.callback.input.PressMouseCallback.class, () -> (io.vlinx.webview.browser.callback.input.PressMouseCallback.Params) () ->
                io.vlinx.webview.ui.event.MousePressed.newBuilder(io.vlinx.webview.ui.Point.of(x, y)).button(uiButtonOf(button)).clickCount(clickCount)
                        .keyModifiers(keyModifiersOf(modifiers)).mouseModifiers(mouseModifiersOf(modifiers)).build())) return SUPPRESSED_INPUT;
        return sendMouse(1, x, y, button, clickCount, modifiers, 0, 0);
    }

    public CompletableFuture<Void> sendMouseRelease(int x, int y, MouseButton button, int clickCount, int modifiers) {
        if (inputSuppressed(io.vlinx.webview.browser.callback.input.ReleaseMouseCallback.class, () -> (io.vlinx.webview.browser.callback.input.ReleaseMouseCallback.Params) () ->
                io.vlinx.webview.ui.event.MouseReleased.newBuilder(io.vlinx.webview.ui.Point.of(x, y)).button(uiButtonOf(button)).clickCount(clickCount)
                        .keyModifiers(keyModifiersOf(modifiers)).mouseModifiers(mouseModifiersOf(modifiers)).build())) return SUPPRESSED_INPUT;
        return sendMouse(2, x, y, button, clickCount, modifiers, 0, 0);
    }

    public CompletableFuture<Void> sendMouseWheel(int x, int y, int deltaX, int deltaY, int modifiers) {
        if (inputSuppressed(io.vlinx.webview.browser.callback.input.MoveMouseWheelCallback.class, () -> (io.vlinx.webview.browser.callback.input.MoveMouseWheelCallback.Params) () ->
                io.vlinx.webview.ui.event.MouseWheel.newBuilder(io.vlinx.webview.ui.Point.of(x, y)).deltaX(deltaX).deltaY(deltaY)
                        .keyModifiers(keyModifiersOf(modifiers)).build())) return SUPPRESSED_INPUT;
        return sendMouse(3, x, y, MouseButton.LEFT, 0, modifiers, deltaX, deltaY);
    }

    /**
     * Pointer entered the viewport from outside. Treated as a mouse move by the engine so the page
     * receives {@code mouseover} / {@code mouseenter}. Corresponds to JxBrowser's {@code MouseEntered}.
     */
    public CompletableFuture<Void> sendMouseEnter(int x, int y, int modifiers) {
        if (inputSuppressed(io.vlinx.webview.browser.callback.input.EnterMouseCallback.class, () -> (io.vlinx.webview.browser.callback.input.EnterMouseCallback.Params) () ->
                io.vlinx.webview.ui.event.MouseEntered.newBuilder(io.vlinx.webview.ui.Point.of(x, y)).keyModifiers(keyModifiersOf(modifiers))
                        .mouseModifiers(mouseModifiersOf(modifiers)).build())) return SUPPRESSED_INPUT;
        return sendMouse(0, x, y, MouseButton.LEFT, 0, modifiers, 0, 0);
    }

    /**
     * Pointer left the viewport. Dispatches {@code mouseout} / {@code mouseleave} in the page and
     * clears {@code :hover} state. Corresponds to JxBrowser's {@code MouseExited}.
     *
     * @param x last pointer X coordinate before leaving (typically on the viewport edge)
     */
    public CompletableFuture<Void> sendMouseLeave(int x, int y, int modifiers) {
        if (inputSuppressed(io.vlinx.webview.browser.callback.input.ExitMouseCallback.class, () -> (io.vlinx.webview.browser.callback.input.ExitMouseCallback.Params) () ->
                io.vlinx.webview.ui.event.MouseExited.newBuilder(io.vlinx.webview.ui.Point.of(x, y)).keyModifiers(keyModifiersOf(modifiers))
                        .mouseModifiers(mouseModifiersOf(modifiers)).build())) return SUPPRESSED_INPUT;
        return sendMouse(4, x, y, MouseButton.LEFT, 0, modifiers, 0, 0);
    }

    /** Object-form overload of {@link #sendMouseEnter}. */
    public CompletableFuture<Void> dispatch(io.vlinx.webview.ui.event.MouseEntered event) {
        if (inputSuppressed(io.vlinx.webview.browser.callback.input.EnterMouseCallback.class, () -> (io.vlinx.webview.browser.callback.input.EnterMouseCallback.Params) () -> event)) return SUPPRESSED_INPUT;
        return sendMouse(0, event.location().x(), event.location().y(), MouseButton.LEFT, 0,
                modifiersOf(event.keyModifiers()) | mouseBitsOf(event.mouseModifiers()), 0, 0);
    }

    /** Object-form overload of {@link #sendMouseLeave}. */
    public CompletableFuture<Void> dispatch(io.vlinx.webview.ui.event.MouseExited event) {
        if (inputSuppressed(io.vlinx.webview.browser.callback.input.ExitMouseCallback.class, () -> (io.vlinx.webview.browser.callback.input.ExitMouseCallback.Params) () -> event)) return SUPPRESSED_INPUT;
        return sendMouse(4, event.location().x(), event.location().y(), MouseButton.LEFT, 0,
                modifiersOf(event.keyModifiers()) | mouseBitsOf(event.mouseModifiers()), 0, 0);
    }

    // ---------------------------------------------------------------- JxBrowser-style keyboard and mouse events

    /** Dispatches a mouse button press. {@code BACK} / {@code FORWARD} are sent via DevTools (CEF only accepts left/middle/right); {@code NO_BUTTON} and {@code ERASER} move the pointer only. */
    public CompletableFuture<Void> dispatch(io.vlinx.webview.ui.event.MousePressed event) {
        if (inputSuppressed(io.vlinx.webview.browser.callback.input.PressMouseCallback.class, () -> (io.vlinx.webview.browser.callback.input.PressMouseCallback.Params) () -> event)) return SUPPRESSED_INPUT;
        return mouseButton(true, event.location(), event.button(), event.clickCount(),
                modifiersOf(event.keyModifiers()) | mouseBitsOf(event.mouseModifiers()));
    }

    /** Dispatches a mouse button release using the same button routing rules as {@link #dispatch(io.vlinx.webview.ui.event.MousePressed)}. */
    public CompletableFuture<Void> dispatch(io.vlinx.webview.ui.event.MouseReleased event) {
        if (inputSuppressed(io.vlinx.webview.browser.callback.input.ReleaseMouseCallback.class, () -> (io.vlinx.webview.browser.callback.input.ReleaseMouseCallback.Params) () -> event)) return SUPPRESSED_INPUT;
        return mouseButton(false, event.location(), event.button(), event.clickCount(),
                modifiersOf(event.keyModifiers()) | mouseBitsOf(event.mouseModifiers()));
    }

    /** Moves the pointer without active button drag (use {@link io.vlinx.webview.ui.event.MouseDragged} while dragging). */
    public CompletableFuture<Void> dispatch(io.vlinx.webview.ui.event.MouseMoved event) {
        if (inputSuppressed(io.vlinx.webview.browser.callback.input.MoveMouseCallback.class, () -> (io.vlinx.webview.browser.callback.input.MoveMouseCallback.Params) () -> event)) return SUPPRESSED_INPUT;
        return sendMouse(0, event.location().x(), event.location().y(), MouseButton.LEFT, 0,
                modifiersOf(event.keyModifiers()) | mouseBitsOf(event.mouseModifiers()), 0, 0);
    }

    /** Moves the pointer with the dragged button's down-flag set so the page observes a drag move. */
    public CompletableFuture<Void> dispatch(io.vlinx.webview.ui.event.MouseDragged event) {
        int bits = modifiersOf(event.keyModifiers()) | mouseBitsOf(event.mouseModifiers());
        bits |= switch (event.button()) {
            case PRIMARY -> EventModifiers.LEFT_BUTTON_DOWN;
            case MIDDLE -> EventModifiers.MIDDLE_BUTTON_DOWN;
            case SECONDARY -> EventModifiers.RIGHT_BUTTON_DOWN;
            default -> 0;
        };
        return sendMouse(0, event.location().x(), event.location().y(), MouseButton.LEFT, 0, bits, 0, 0);
    }

    /**
     * Dispatches a mouse wheel scroll. Unit-scroll deltas are in pixels (rounded for the engine),
     * while block-scroll deltas are in pages; positive values scroll up/left, matching CEF.
     *
     * <p>Because CEF ignores the page-scroll flag in off-screen mode, {@code BLOCK_SCROLL} deltas
     * are scaled by the current logical viewport width/height before forwarding so the page scrolls
     * by full pages.
     */
    public CompletableFuture<Void> dispatch(io.vlinx.webview.ui.event.MouseWheel event) {
        if (inputSuppressed(io.vlinx.webview.browser.callback.input.MoveMouseWheelCallback.class, () -> (io.vlinx.webview.browser.callback.input.MoveMouseWheelCallback.Params) () -> event)) return SUPPRESSED_INPUT;
        int bits = modifiersOf(event.keyModifiers());
        float dx = event.deltaX(), dy = event.deltaY();
        if (event.scrollType() == io.vlinx.webview.ui.ScrollType.BLOCK_SCROLL) {
            FrameBuffer current = frames;
            dx *= current.logicalWidth();
            dy *= current.logicalHeight();
        }
        return sendMouse(3, event.location().x(), event.location().y(), MouseButton.LEFT, 0, bits,
                Math.round(dx), Math.round(dy));
    }

    /** Dispatches a key press ({@code RAW_KEY_DOWN}) with virtual key code, platform native key code, modifiers, and key location. */
    public CompletableFuture<Void> dispatch(io.vlinx.webview.ui.event.KeyPressed event) {
        if (inputSuppressed(io.vlinx.webview.browser.callback.input.PressKeyCallback.class, () -> (io.vlinx.webview.browser.callback.input.PressKeyCallback.Params) () -> event)) return SUPPRESSED_INPUT;
        return sendTypedKey(KeyEventKind.RAW_KEY_DOWN, event, event.keyChar());
    }

    /** Dispatches a typed character ({@code CHAR}). */
    public CompletableFuture<Void> dispatch(io.vlinx.webview.ui.event.KeyTyped event) {
        if (inputSuppressed(io.vlinx.webview.browser.callback.input.TypeKeyCallback.class, () -> (io.vlinx.webview.browser.callback.input.TypeKeyCallback.Params) () -> event)) return SUPPRESSED_INPUT;
        return sendTypedKey(KeyEventKind.CHAR, event, event.keyChar());
    }

    /** Dispatches a key release ({@code KEY_UP}). */
    public CompletableFuture<Void> dispatch(io.vlinx.webview.ui.event.KeyReleased event) {
        if (inputSuppressed(io.vlinx.webview.browser.callback.input.ReleaseKeyCallback.class, () -> (io.vlinx.webview.browser.callback.input.ReleaseKeyCallback.Params) () -> event)) return SUPPRESSED_INPUT;
        return sendTypedKey(KeyEventKind.KEY_UP, event, '\0');
    }

    private CompletableFuture<Void> sendTypedKey(KeyEventKind kind, io.vlinx.webview.ui.event.KeyEvent event, char character) {
        int bits = modifiersOf(event.keyModifiers()) | switch (event.keyLocation()) {
            case LEFT -> 1 << 10;            // EVENTFLAG_IS_LEFT
            case RIGHT -> 1 << 11;           // EVENTFLAG_IS_RIGHT
            case NUMERIC_KEYPAD -> 1 << 9;   // EVENTFLAG_IS_KEY_PAD
            default -> 0;
        };
        int windowsKeyCode = event.keyCode().number();
        char effective = character != 0 ? character : implicitCharacter(windowsKeyCode, event.keyModifiers().isShiftDown());
        int nativeKeyCode = NativeKeyCodes.fromWindowsVirtualKey(windowsKeyCode,
                event.keyLocation() == io.vlinx.webview.ui.KeyLocation.RIGHT,
                event.keyLocation() == io.vlinx.webview.ui.KeyLocation.NUMERIC_KEYPAD);
        return rawKey(kind, windowsKeyCode, nativeKeyCode, bits, effective, effective);
    }

    /**
     * Infers a character from the virtual key code when the caller leaves it unset ({@code '\0'}).
     * On macOS, CEF misinterprets non-modifier key-up events with character {@code 0} as an extra
     * key-down, and printable keys also rely on the character to populate {@code KeyboardEvent.key}.
     * Modifier keys return {@code 0}.
     */
    private static char implicitCharacter(int vk, boolean shift) {
        if (vk >= 0x41 && vk <= 0x5A) return (char) (shift ? vk : vk + 32);
        if (vk >= 0x30 && vk <= 0x39) return shift ? ")!@#$%^&*(".charAt(vk - 0x30) : (char) vk;
        if (vk >= 0x60 && vk <= 0x69) return (char) ('0' + vk - 0x60);
        return switch (vk) {
            case 0x08 -> '\b';
            case 0x09 -> '\t';
            case 0x0D -> '\r';
            case 0x1B -> (char) 0x1B;
            case 0x20 -> ' ';
            case 0x2E -> (char) 0x7F;
            case 0x6A -> '*';
            case 0x6B -> '+';
            case 0x6D -> '-';
            case 0x6E -> '.';
            case 0x6F -> '/';
            case 0xBA -> shift ? ':' : ';';
            case 0xBB -> shift ? '+' : '=';
            case 0xBC -> shift ? '<' : ',';
            case 0xBD -> shift ? '_' : '-';
            case 0xBE -> shift ? '>' : '.';
            case 0xBF -> shift ? '?' : '/';
            case 0xC0 -> shift ? '~' : '`';
            case 0xDB -> shift ? '{' : '[';
            case 0xDC -> shift ? '|' : '\\';
            case 0xDD -> shift ? '}' : ']';
            case 0xDE -> shift ? '"' : '\'';
            // macOS NSEvent function-key code points (NSUpArrowFunctionKey, etc.); ignored on key-up by other platforms.
            case 0x26 -> (char) 0xF700;
            case 0x28 -> (char) 0xF701;
            case 0x25 -> (char) 0xF702;
            case 0x27 -> (char) 0xF703;
            case 0x2D -> (char) 0xF727;
            case 0x24 -> (char) 0xF729;
            case 0x23 -> (char) 0xF72B;
            case 0x21 -> (char) 0xF72C;
            case 0x22 -> (char) 0xF72D;
            default -> vk >= 0x70 && vk <= 0x87 ? (char) (0xF704 + vk - 0x70) : 0;
        };
    }

    private CompletableFuture<Void> mouseButton(boolean press, io.vlinx.webview.ui.Point at,
                                                io.vlinx.webview.ui.MouseButton button, int clickCount, int bits) {
        int count = Math.max(clickCount, 1);
        return switch (button) {
            case PRIMARY -> sendMouse(press ? 1 : 2, at.x(), at.y(), MouseButton.LEFT, count, bits, 0, 0);
            case MIDDLE -> sendMouse(press ? 1 : 2, at.x(), at.y(), MouseButton.MIDDLE, count, bits, 0, 0);
            case SECONDARY -> sendMouse(press ? 1 : 2, at.x(), at.y(), MouseButton.RIGHT, count, bits, 0, 0);
            case BACK, FORWARD -> devToolsCall("Input.dispatchMouseEvent", "{\"type\":\""
                    + (press ? "mousePressed" : "mouseReleased") + "\",\"x\":" + at.x() + ",\"y\":" + at.y()
                    + ",\"button\":\"" + (button == io.vlinx.webview.ui.MouseButton.BACK ? "back" : "forward")
                    + "\",\"clickCount\":" + count + "}").thenApply(ignored -> null);
            default -> sendMouse(0, at.x(), at.y(), MouseButton.LEFT, 0, bits, 0, 0);
        };
    }

    /** Maps {@link io.vlinx.webview.ui.MouseModifiers} to button-down bits in {@link EventModifiers}. */
    private static int mouseBitsOf(io.vlinx.webview.ui.MouseModifiers modifiers) {
        int bits = 0;
        if (modifiers.isPrimaryButtonDown()) bits |= EventModifiers.LEFT_BUTTON_DOWN;
        if (modifiers.isMiddleButtonDown()) bits |= EventModifiers.MIDDLE_BUTTON_DOWN;
        if (modifiers.isSecondaryButtonDown()) bits |= EventModifiers.RIGHT_BUTTON_DOWN;
        return bits;
    }

    /**
     * Dispatches a touch-start event; see {@link #dispatch(io.vlinx.webview.ui.event.TouchEvent)}.
     * Corresponds to JxBrowser's {@code dispatch(TouchStarted)}.
     */
    public CompletableFuture<Void> dispatch(io.vlinx.webview.ui.event.TouchStarted event) {
        return dispatch((io.vlinx.webview.ui.event.TouchEvent) event);
    }

    /** Same as {@link #dispatch(io.vlinx.webview.ui.event.TouchEvent)}; corresponds to JxBrowser's {@code dispatch(TouchMoved)}. */
    public CompletableFuture<Void> dispatch(io.vlinx.webview.ui.event.TouchMoved event) {
        return dispatch((io.vlinx.webview.ui.event.TouchEvent) event);
    }

    /** Same as {@link #dispatch(io.vlinx.webview.ui.event.TouchEvent)}; corresponds to JxBrowser's {@code dispatch(TouchEnded)}. */
    public CompletableFuture<Void> dispatch(io.vlinx.webview.ui.event.TouchEnded event) {
        return dispatch((io.vlinx.webview.ui.event.TouchEvent) event);
    }

    /** Same as {@link #dispatch(io.vlinx.webview.ui.event.TouchEvent)}; corresponds to JxBrowser's {@code dispatch(TouchCanceled)}. */
    public CompletableFuture<Void> dispatch(io.vlinx.webview.ui.event.TouchCanceled event) {
        return dispatch((io.vlinx.webview.ui.event.TouchEvent) event);
    }

    /**
     * Injects a touch event ({@link io.vlinx.webview.ui.event.TouchStarted},
     * {@link io.vlinx.webview.ui.event.TouchMoved}, {@link io.vlinx.webview.ui.event.TouchEnded}, or
     * {@link io.vlinx.webview.ui.event.TouchCanceled}).
     *
     * <p>The engine consumes {@code changedTouches()}, forwarding each touch point with the corresponding
     * press/move/release/cancel state; keep the same touch ID for a finger from press through release.
     * The page receives trusted ({@code isTrusted == true}) {@code touchstart} / {@code touchmove} /
     * {@code touchend} / {@code touchcancel} events.
     *
     * <p>Note two Chromium behaviors: {@code Touch.identifier} in the page is renumbered starting at {@code 0}
     * (though consistent across the touch lifetime), and movements smaller than Chromium's touch-slop
     * threshold (~10-15 DIP) do not emit {@code touchmove}.
     */
    public CompletableFuture<Void> dispatch(io.vlinx.webview.ui.event.TouchEvent event) {
        boolean suppressed = event instanceof io.vlinx.webview.ui.event.TouchStarted started
                ? inputSuppressed(io.vlinx.webview.browser.callback.input.StartTouchCallback.class, () -> (io.vlinx.webview.browser.callback.input.StartTouchCallback.Params) () -> started)
                : event instanceof io.vlinx.webview.ui.event.TouchMoved moved
                ? inputSuppressed(io.vlinx.webview.browser.callback.input.MoveTouchCallback.class, () -> (io.vlinx.webview.browser.callback.input.MoveTouchCallback.Params) () -> moved)
                : event instanceof io.vlinx.webview.ui.event.TouchEnded ended
                ? inputSuppressed(io.vlinx.webview.browser.callback.input.EndTouchCallback.class, () -> (io.vlinx.webview.browser.callback.input.EndTouchCallback.Params) () -> ended)
                : event instanceof io.vlinx.webview.ui.event.TouchCanceled canceled
                && inputSuppressed(io.vlinx.webview.browser.callback.input.CancelTouchCallback.class, () -> (io.vlinx.webview.browser.callback.input.CancelTouchCallback.Params) () -> canceled);
        if (suppressed) return SUPPRESSED_INPUT;
        BodyWriter body = new BodyWriter()
                .i32(modifiersOf(event.keyModifiers()))
                .i32(event.changedTouches().size());
        for (io.vlinx.webview.ui.TouchPoint point : event.changedTouches()) {
            body.i32(point.id())
                    .i32(point.positionInWidget().x())
                    .i32(point.positionInWidget().y())
                    .f64(point.radiusX())
                    .f64(point.radiusY())
                    .f64(point.rotationAngle())
                    .f64(point.force())
                    .u8(event.kind().state().code());
        }
        return send(MessageType.TOUCH, body.toBytes());
    }

    /** Returns {@code true} if blocking synchronously for a host reply on the current thread would deadlock (control reader thread or built-in event thread). */
    private boolean mustNotBlock() {
        return channel.isReaderThread() || Thread.currentThread() == eventThread;
    }

    /** Returns {@code true} if blocking synchronously for a host reply on the current thread would deadlock. <b>Internal use</b> by subsystem packages. */
    public boolean mustNotBlockHere() {
        return mustNotBlock();
    }

    /** Shared helper for JxBrowser-style synchronous methods: blocks up to 30s on the caller thread, rejecting calls from the reader or event thread. */
    private <T> T awaitSync(CompletableFuture<T> future, String what) {
        if (mustNotBlock()) {
            throw new IllegalStateException("Cannot block synchronously for " + what + " on the control channel reader thread or event thread; use the async variant instead");
        }
        try {
            return future.get(30, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for " + what, e);
        } catch (java.util.concurrent.ExecutionException e) {
            if (!isAlive()) throw new ObjectClosedException("Browser is closed");
            Throwable cause = e.getCause() instanceof java.util.concurrent.CompletionException c && c.getCause() != null ? c.getCause() : e.getCause();
            if (cause instanceof RuntimeException runtime) throw runtime;
            throw new IllegalStateException("Failed to obtain " + what + ": " + cause.getMessage(), cause);
        } catch (java.util.concurrent.TimeoutException e) {
            throw new IllegalStateException("Timed out waiting for " + what, e);
        }
    }

    private static final CompletableFuture<Void> SUPPRESSED_INPUT = CompletableFuture.completedFuture(null);

    /**
     * Synchronously consults an input callback if registered; suppresses input only when {@code suppress()}
     * is returned. Uncaught exceptions or other return values allow input through. Avoids allocating event
     * objects when no callback is registered.
     */
    private boolean inputSuppressed(Class<?> callbackType, java.util.function.Supplier<?> params) {
        Object callback = callbacks.get(callbackType);
        if (callback == null) return false;
        try {
            @SuppressWarnings("unchecked")
            var sync = (io.vlinx.webview.callback.SyncCallback<Object, Object>) callback;
            return io.vlinx.webview.browser.callback.input.InputResponses.isSuppress(sync.on(params.get()));
        } catch (Throwable error) {
            return false;
        }
    }

    /** Converts protocol modifier bits to {@link io.vlinx.webview.ui.KeyModifiers}. */
    private static io.vlinx.webview.ui.KeyModifiers keyModifiersOf(int bits) {
        return io.vlinx.webview.ui.KeyModifiers.newBuilder()
                .shiftDown((bits & EventModifiers.SHIFT) != 0)
                .controlDown((bits & EventModifiers.CONTROL) != 0)
                .altDown((bits & EventModifiers.ALT) != 0)
                .metaDown((bits & EventModifiers.COMMAND) != 0)
                .altGraphDown((bits & EventModifiers.ALT_GRAPH) != 0)
                .build();
    }

    /** Converts protocol mouse-button bits to {@link io.vlinx.webview.ui.MouseModifiers}. */
    private static io.vlinx.webview.ui.MouseModifiers mouseModifiersOf(int bits) {
        return io.vlinx.webview.ui.MouseModifiers.newBuilder()
                .primaryButtonDown((bits & EventModifiers.LEFT_BUTTON_DOWN) != 0)
                .middleButtonDown((bits & EventModifiers.MIDDLE_BUTTON_DOWN) != 0)
                .secondaryButtonDown((bits & EventModifiers.RIGHT_BUTTON_DOWN) != 0)
                .build();
    }

    private static io.vlinx.webview.ui.MouseButton uiButtonOf(MouseButton button) {
        return switch (button) {
            case LEFT -> io.vlinx.webview.ui.MouseButton.PRIMARY;
            case MIDDLE -> io.vlinx.webview.ui.MouseButton.MIDDLE;
            case RIGHT -> io.vlinx.webview.ui.MouseButton.SECONDARY;
        };
    }

    /** Converts protocol key-location flags ({@code EVENTFLAG_IS_KEY_PAD} / {@code IS_LEFT} / {@code IS_RIGHT}) to {@link io.vlinx.webview.ui.KeyLocation}. */
    private static io.vlinx.webview.ui.KeyLocation keyLocationOf(int bits) {
        if ((bits & (1 << 9)) != 0) return io.vlinx.webview.ui.KeyLocation.NUMERIC_KEYPAD;
        if ((bits & (1 << 10)) != 0) return io.vlinx.webview.ui.KeyLocation.LEFT;
        if ((bits & (1 << 11)) != 0) return io.vlinx.webview.ui.KeyLocation.RIGHT;
        return io.vlinx.webview.ui.KeyLocation.STANDARD;
    }

    /** Converts {@link io.vlinx.webview.ui.KeyModifiers} to protocol modifier bits. */
    private static int modifiersOf(io.vlinx.webview.ui.KeyModifiers modifiers) {
        int bits = 0;
        if (modifiers.isShiftDown()) {
            bits |= EventModifiers.SHIFT;
        }
        if (modifiers.isControlDown()) {
            bits |= EventModifiers.CONTROL;
        }
        if (modifiers.isAltDown()) {
            bits |= EventModifiers.ALT;
        }
        if (modifiers.isMetaDown()) {
            bits |= EventModifiers.COMMAND;
        }
        if (modifiers.isAltGraphDown()) {
            bits |= EventModifiers.ALT_GRAPH;
        }
        return bits;
    }

    /**
     * Updates the browser's input focus state on the host.
     *
     * <p><b>Key events are silently dropped by CEF unless focus is granted.</b> In off-screen mode
     * there is no native window for CEF to query focus from, so it defaults to unfocused.
     *
     * <p>Forward both focus-gained and focus-lost transitions so the blinking text caret hides when
     * focus moves away from the embedding component.
     */
    public CompletableFuture<Void> setFocus(boolean focused) {
        return send(MessageType.FOCUS, new BodyWriter().u8(focused ? 1 : 0).toBytes());
    }

    /** Grants input focus to the browser ({@code document.hasFocus()} becomes {@code true}). Corresponds to JxBrowser's {@code focus()}. */
    public void focus() {
        awaitSync(setFocus(true), "focus");
    }

    /** Removes input focus from the browser (dispatches {@code blur} in the page). Corresponds to JxBrowser's {@code unfocus()}. */
    public void unfocus() {
        awaitSync(setFocus(false), "unfocus");
    }

    /**
     * Sends a low-level keyboard event.
     *
     * <p><b>A complete keystroke typically consists of three events</b>:
     * {@link KeyEventKind#RAW_KEY_DOWN}, {@link KeyEventKind#CHAR}, and {@link KeyEventKind#KEY_UP}.
     * Sending only {@code RAW_KEY_DOWN} handles navigation/editing keys (arrows, backspace) without
     * inserting text; sending only {@code CHAR} inserts text without triggering keyboard shortcuts.
     * UI toolkit views handle this sequence automatically; see {@link KeyTranslation} for Swing helpers.
     *
     * @param windowsKeyCode      Windows virtual key code (ignored on macOS, required on Windows and Linux;
     *                            see {@link WindowsKeyCodes#fromSwing(int)})
     * @param nativeKeyCode       platform native key code (macOS {@code NSEvent.keyCode}, which determines
     *                            the key on macOS; see {@link NativeKeyCodes#fromSwing(int)})
     * @param character           generated character for this event
     * @param unmodifiedCharacter character produced without modifiers, used by Chromium for shortcut matching
     *                            (when both {@code character} and {@code unmodifiedCharacter} are {@code 0} on
     *                            macOS, CEF treats the event as a modifier key transition)
     */
    public CompletableFuture<Void> sendKey(KeyEventKind kind,
                                           int windowsKeyCode,
                                           int nativeKeyCode,
                                           int modifiers,
                                           char character,
                                           char unmodifiedCharacter) {
        io.vlinx.webview.ui.KeyCode code = io.vlinx.webview.ui.KeyCode.forNumber(windowsKeyCode);
        io.vlinx.webview.ui.KeyLocation location = keyLocationOf(modifiers);
        boolean suppressed = switch (kind) {
            case RAW_KEY_DOWN, KEY_DOWN -> inputSuppressed(io.vlinx.webview.browser.callback.input.PressKeyCallback.class, () -> (io.vlinx.webview.browser.callback.input.PressKeyCallback.Params) () ->
                    io.vlinx.webview.ui.event.KeyPressed.newBuilder(code).keyModifiers(keyModifiersOf(modifiers)).keyLocation(location).keyChar(character).build());
            case CHAR -> inputSuppressed(io.vlinx.webview.browser.callback.input.TypeKeyCallback.class, () -> (io.vlinx.webview.browser.callback.input.TypeKeyCallback.Params) () ->
                    io.vlinx.webview.ui.event.KeyTyped.newBuilder(code).keyModifiers(keyModifiersOf(modifiers)).keyLocation(location).keyChar(character).build());
            case KEY_UP -> inputSuppressed(io.vlinx.webview.browser.callback.input.ReleaseKeyCallback.class, () -> (io.vlinx.webview.browser.callback.input.ReleaseKeyCallback.Params) () ->
                    io.vlinx.webview.ui.event.KeyReleased.newBuilder(code).keyModifiers(keyModifiersOf(modifiers)).keyLocation(location).build());
        };
        if (suppressed) return SUPPRESSED_INPUT;
        return rawKey(kind, windowsKeyCode, nativeKeyCode, modifiers, character, unmodifiedCharacter);
    }

    private CompletableFuture<Void> rawKey(KeyEventKind kind, int windowsKeyCode, int nativeKeyCode, int modifiers,
                                           char character, char unmodifiedCharacter) {
        byte[] body = new BodyWriter()
                .u8(kind.code())
                .i32(windowsKeyCode)
                .i32(nativeKeyCode)
                .i32(modifiers)
                .u16(character)
                .u16(unmodifiedCharacter)
                .toBytes();
        return send(MessageType.KEY, body);
    }

    // ---------------------------------------------------------------- Input method (IME)

    /**
     * Updates the active IME composition (preedit) string displayed before a candidate is committed.
     *
     * <p>CJK input methods operate in two phases: preedit composition (underlined provisional text)
     * followed by commit (see {@link #imeCommitText}). CEF requires both calls to render in-progress
     * preedit text and insert the finalized string.
     *
     * @param text        provisional preedit text
     * @param underlines  underline ranges and styles within {@code text}
     * @param replacement existing text range to replace, typically {@link TextRange#NONE} (macOS only)
     * @param selection   selected/highlighted range within {@code text}
     */
    public CompletableFuture<Void> imeSetComposition(String text,
                                                     List<CompositionUnderline> underlines,
                                                     TextRange replacement,
                                                     TextRange selection) {
        BodyWriter writer = new BodyWriter().string(text).i32(underlines.size());
        for (CompositionUnderline underline : underlines) {
            writer.i32(underline.from())
                    .i32(underline.to())
                    .i32(underline.color())
                    .i32(underline.backgroundColor())
                    .u8(underline.thick() ? 1 : 0)
                    .u8(underline.style().code());
        }
        writeRange(writer, replacement);
        writeRange(writer, selection);
        return send(MessageType.IME_SET_COMPOSITION, writer.toBytes());
    }

    /**
     * Commits finalized IME text into the focused editable element, ending preedit composition.
     *
     * @param relativeCursorPos cursor offset adjustment after commit (effective on macOS only, like {@code replacement})
     */
    public CompletableFuture<Void> imeCommitText(String text,
                                                 TextRange replacement,
                                                 int relativeCursorPos) {
        BodyWriter writer = new BodyWriter().string(text);
        writeRange(writer, replacement);
        writer.i32(relativeCursorPos);
        return send(MessageType.IME_COMMIT_TEXT, writer.toBytes());
    }

    /**
     * Commits the current preedit composition text in place as finalized input.
     *
     * @param keepSelection if {@code false}, clears the current text selection
     */
    public CompletableFuture<Void> imeFinishComposing(boolean keepSelection) {
        return send(MessageType.IME_FINISH_COMPOSING,
                new BodyWriter().u8(keepSelection ? 1 : 0).toBytes());
    }

    /** Cancels active preedit composition and discards provisional text (e.g. when pressing Escape). */
    public CompletableFuture<Void> imeCancelComposition() {
        return send(MessageType.IME_CANCEL_COMPOSITION, new byte[0]);
    }

    private static void writeRange(BodyWriter writer, TextRange range) {
        TextRange value = range == null ? TextRange.NONE : range;
        writer.i32(value.from()).i32(value.to());
    }

    private CompletableFuture<Void> sendMouse(int kind,
                                              int x,
                                              int y,
                                              MouseButton button,
                                              int clickCount,
                                              int modifiers,
                                              int deltaX,
                                              int deltaY) {
        byte[] body = new BodyWriter()
                .u8(kind)
                .i32(x)
                .i32(y)
                .u8(button.code())
                .u8(clickCount)
                .i32(modifiers)
                .i32(deltaX)
                .i32(deltaY)
                .toBytes();
        return send(MessageType.MOUSE, body);
    }

    // ---------------------------------------------------------------- JavaScript

    /**
     * Evaluates JavaScript code in the main frame and returns its result.
     *
     * <p>JavaScript values map to Java types as follows: numbers become {@link Integer} or {@link Double},
     * strings become {@link String}, booleans become {@link Boolean}, and {@code null}/{@code undefined}
     * become {@code null}. Objects and arrays remain in the render process and are returned as a
     * {@link io.vlinx.webview.js.JsObject} handle (such as {@code JsArray}, {@code JsFunction}, or
     * {@code JsPromise}) with property/method access and a JSON snapshot; call {@code close()} when finished.
     *
     * <p>If evaluation throws in JavaScript, the future completes exceptionally with {@link JsException}
     * carrying the V8 error message and line number.
     *
     * <p>Evaluation runs asynchronously in the render process; if a navigation is currently initializing
     * the renderer, completion waits until the context is ready.
     */
    public CompletableFuture<Object> executeJavaScript(String code) {
        return executeJavaScript(code, "vlx://executeJavaScript", 0);
    }

    /**
     * Evaluates JavaScript code in the main frame with an explicit source URL and starting line number
     * for stack traces and DevTools display.
     */
    public CompletableFuture<Object> executeJavaScript(String code, String sourceUrl, int startLine) {
        byte[] body = new BodyWriter().string(code).string(sourceUrl).i32(startLine).toBytes();
        return channel.request(MessageType.EXECUTE_JS, body).thenApply(response -> {
            requireOk(response);
            return JsValues.read(response.reader(), this::wrapJsObject, dom::materializeJavaScriptNode, javaObjects::get);
        });
    }

    /** Internal frame-targeted JavaScript evaluation. Returned object handles stay bound to {@code frameId}; cross-origin rules are enforced by the host. */
    public CompletableFuture<Object> executeJavaScriptInFrame(String frameId, String code) {
        byte[] body = frameScriptBody(frameId, code);
        return channel.request(MessageType.EXECUTE_FRAME_JS, body).thenApply(response -> readJsResult(frameId, response));
    }

    /** Internal synchronous frame-targeted evaluation using inline completion so waiting on the event executor does not deadlock. */
    public Object executeJavaScriptInFrameInline(String frameId, String code) {
        if (channel.isReaderThread()) throw new io.vlinx.webview.dom.DomThreadException(
                "Cannot wait for frame script response on the control channel reader thread");
        try {
            return readJsResult(frameId, channel.requestInline(MessageType.EXECUTE_FRAME_JS,
                    frameScriptBody(frameId, code)).get(30, TimeUnit.SECONDS));
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new JsException("Interrupted while waiting for frame script result");
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException error) {
            throw new JsException("Failed while waiting for frame script result: " + error.getMessage());
        }
    }

    private byte[] frameScriptBody(String frameId, String code) {
        java.util.Objects.requireNonNull(frameId, "frameId");
        java.util.Objects.requireNonNull(code, "code");
        if (closing.get()) throw new IllegalStateException("Browser is closed");
        return new BodyWriter().string(frameId).string(code).string("vlx://frame/executeJavaScript").i32(0).toBytes();
    }

    private Object readJsResult(String frameId, Message response) {
        requireOk(response);
        return JsValues.read(response.reader(), jsObjectsIn(frameId), dom::materializeJavaScriptNode, javaObjects::get);
    }

    /**
     * Returns a handle to the main frame's global {@code window} object (e.g.
     * {@code browser.window().thenApply(w -> w.property("document"))}). Each call allocates a fresh
     * handle that should be closed when no longer needed.
     */
    public CompletableFuture<io.vlinx.webview.js.JsObject> window() {
        return jsTransport.objectOp(0, io.vlinx.webview.js.JsObjects.OP_APPLY,
                "(function (g) { return g; })").thenApply(value -> {
                    if (value instanceof io.vlinx.webview.js.JsObject object) {
                        return object;
                    }
                    throw new JsException("Failed to obtain the page global window object");
                });
    }

    // ---------------------------------------------------------------- DevTools Protocol and runtime settings

    /**
     * Invokes a Chrome DevTools Protocol (CDP) method directly (e.g. {@code Emulation.setDeviceMetricsOverride}).
     * Serves as an escape hatch for Chromium capabilities not exposed as dedicated methods.
     *
     * @param method     CDP method name, such as {@code Page.captureSnapshot}
     * @param paramsJson JSON object string of parameters, or {@code "{}"} when none
     * @return JSON result string; completes exceptionally with {@link IOException} if CDP reports an error
     */
    public CompletableFuture<String> devToolsCall(String method, String paramsJson) {
        byte[] body = new BodyWriter().string(method).string(paramsJson == null ? "{}" : paramsJson).toBytes();
        return channel.request(MessageType.DEVTOOLS_CALL, body).thenApply(response -> {
            requireOk(response);
            List<String> values = Results.strings(response);
            return values.isEmpty() ? "{}" : values.get(0);
        });
    }

    /** Reads the effective User-Agent string synchronously from {@code navigator.userAgent}; use {@link #userAgentAsync()} for non-blocking access. */
    public String userAgent() {
        return awaitSync(userAgentAsync(), "userAgent");
    }

    public CompletableFuture<String> userAgentAsync() {
        return network.userAgentAsync();
    }

    /**
     * Overrides the User-Agent string at runtime for subsequent requests and {@code navigator.userAgent}
     * in this browser instance via DevTools {@code Emulation.setUserAgentOverride}. Pass an empty string
     * to restore the engine default.
     */
    public void userAgent(String userAgent) {
        awaitSync(userAgentAsync(userAgent, null), "set userAgent");
    }

    /** Overrides both the User-Agent string and Client Hints metadata ({@code navigator.userAgentData} and {@code Sec-CH-UA-*} headers) synchronously. */
    public void userAgent(String userAgent, io.vlinx.webview.net.UserAgentData data) {
        awaitSync(userAgentAsync(userAgent, data), "set userAgent");
    }

    public CompletableFuture<Void> userAgentAsync(String userAgent) {
        return userAgentAsync(userAgent, null);
    }

    public CompletableFuture<Void> userAgentAsync(String userAgent, io.vlinx.webview.net.UserAgentData data) {
        var params = new java.util.LinkedHashMap<String, Object>();
        params.put("userAgent", userAgent == null ? "" : userAgent);
        String json = Json.stringify(params);
        if (data != null) {
            json = json.substring(0, json.length() - 1) + ",\"userAgentMetadata\":" + data.toJson() + "}";
        }
        userAgentData = data;
        return devToolsCall("Emulation.setUserAgentOverride", json).thenApply(v -> null);
    }

    /** Returns the Client Hints metadata last set via {@link #userAgent(String, io.vlinx.webview.net.UserAgentData)}, or {@code null} if unset. */
    public io.vlinx.webview.net.UserAgentData userAgentData() {
        return userAgentData;
    }

    /** Updates Client Hints metadata while keeping the page's current User-Agent string (synchronous). */
    public void userAgentData(io.vlinx.webview.net.UserAgentData data) {
        awaitSync(userAgentDataAsync(data), "set userAgentData");
    }

    public CompletableFuture<Void> userAgentDataAsync(io.vlinx.webview.net.UserAgentData data) {
        return userAgentAsync().thenCompose(current -> userAgentAsync(current, data));
    }

    /**
     * Saves the current web page to {@code file}. {@link SavePageType#ONLY_HTML} writes the serialized
     * main-frame DOM HTML; {@link SavePageType#MHTML} and {@link SavePageType#COMPLETE_HTML} write a
     * self-contained MHTML archive (including images and stylesheets) via DevTools {@code Page.captureSnapshot}.
     *
     * @param file         destination file path
     * @param resourcesDir JxBrowser compatibility parameter for external resource directory (unused; bundled as MHTML)
     * @return {@code true} if non-empty content was written
     */
    public boolean saveWebPage(java.nio.file.Path file, java.nio.file.Path resourcesDir, SavePageType type) {
        return awaitSync(saveWebPageAsync(file, resourcesDir, type), "saveWebPage");
    }

    /** Asynchronous variant of {@link #saveWebPage(java.nio.file.Path, java.nio.file.Path, SavePageType)}. */
    public CompletableFuture<Boolean> saveWebPageAsync(java.nio.file.Path file, java.nio.file.Path resourcesDir,
                                                       SavePageType type) {
        CompletableFuture<String> content = type == SavePageType.ONLY_HTML
                ? mainFrame().map(Frame::htmlAsync).orElse(CompletableFuture.completedFuture(""))
                : devToolsCall("Page.captureSnapshot", "{\"format\":\"mhtml\"}").thenApply(result -> {
                    Object parsed = Json.parse(result);
                    return parsed instanceof Map<?, ?> map && map.get("data") instanceof String data ? data : "";
                });
        return content.thenApply(text -> {
            try {
                java.nio.file.Files.createDirectories(file.toAbsolutePath().getParent());
                java.nio.file.Files.writeString(file, text);
                return !text.isEmpty();
            } catch (IOException e) {
                throw new CompletionException(e);
            }
        });
    }

    /** Sets the page's default standard and fixed font size via DevTools {@code Page.setFontSizes}. */
    public CompletableFuture<Void> defaultFontSize(io.vlinx.webview.ui.FontSizeInPixels size) {
        defaultFontSize = size;
        return devToolsCall("Page.setFontSizes", "{\"fontSizes\":{\"standard\":" + size.value()
                + ",\"fixed\":" + size.value() + "}}").thenApply(v -> null);
    }

    /** Last configured default font size, or the engine default of {@code 16} pixels if never changed. */
    public io.vlinx.webview.ui.FontSizeInPixels defaultFontSize() {
        return defaultFontSize;
    }

    /**
     * Emulates the {@code prefers-color-scheme} media feature seen by the page via DevTools
     * {@code Emulation.setEmulatedMedia}.
     */
    public CompletableFuture<Void> theme(Theme theme) {
        this.theme = theme;
        String features = theme == Theme.SYSTEM ? "[]"
                : "[{\"name\":\"prefers-color-scheme\",\"value\":\"" + theme.name().toLowerCase() + "\"}]";
        return devToolsCall("Emulation.setEmulatedMedia", "{\"features\":" + features + "}").thenApply(v -> null);
    }

    public Theme theme() {
        return theme;
    }

    /** Sets Chromium's {@code webrtc.ip_handling_policy} preference controlling which local IP addresses WebRTC exposes. */
    public CompletableFuture<Void> webRtcIpHandlingPolicy(WebRtcIpHandlingPolicy policy) {
        return network.preferenceValue("webrtc.ip_handling_policy", policy.value());
    }

    public CompletableFuture<WebRtcIpHandlingPolicy> webRtcIpHandlingPolicy() {
        return network.preferenceValue("webrtc.ip_handling_policy").thenApply(WebRtcIpHandlingPolicy::of);
    }

    /** Returns the currently focused frame synchronously (empty before load completes); use {@link #focusedFrameAsync()} for non-blocking access. */
    public Optional<Frame> focusedFrame() {
        return awaitSync(focusedFrameAsync(), "focusedFrame");
    }

    public CompletableFuture<Optional<Frame>> focusedFrameAsync() {
        return browserOp(BrowserOp.FOCUSED_FRAME, "").thenApply(response -> {
            var records = Results.records(response);
            return records.isEmpty() ? Optional.empty() : Optional.of(dom.mainFrame().frameOf(records.get(0)));
        });
    }

    /**
     * Asynchronously returns all frames in the page with the main frame first. Synchronous
     * JxBrowser-style counterpart: {@link #frames()}.
     */
    public CompletableFuture<List<Frame>> allFrames() {
        return browserOp(BrowserOp.ALL_FRAMES, "").thenApply(response -> {
            List<Frame> frames = new ArrayList<>();
            for (var record : Results.records(response)) {
                frames.add(dom.mainFrame().frameOf(record));
            }
            return List.copyOf(frames);
        });
    }

    private volatile io.vlinx.webview.net.UserAgentData userAgentData;
    private volatile io.vlinx.webview.ui.FontSizeInPixels defaultFontSize = io.vlinx.webview.ui.FontSizeInPixels.of(16);
    private volatile Theme theme = Theme.SYSTEM;

    private volatile boolean videoAccess;
    private volatile boolean audioAccess;
    private final List<String> injectedJs = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final List<String> injectedCss = new java.util.concurrent.CopyOnWriteArrayList<>();

    /** Internal synchronous frame query path using inline completion so waiting threads are woken directly. */
    public Message frameOperationInline(int op, String frameId, String argument) {
        if (channel.isReaderThread()) throw new IllegalStateException("Cannot synchronously query frame on the control channel reader thread");
        byte[] body = new BodyWriter().i32(op).string(frameId).string(argument).toBytes();
        try {
            Message response = channel.requestInline(MessageType.FRAME_OP, body).get(30, TimeUnit.SECONDS);
            requireOk(response);
            return response;
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new CompletionException(error);
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException error) {
            throw new CompletionException(error);
        }
    }

    /** Resolves a {@link Frame} handle from host metadata, reusing the singleton main-frame instance when {@code main} is true. */
    private Frame frameOf(String frameId, boolean main, String name, String url) {
        return dom.mainFrame().frameOf(Map.of("id", frameId == null ? "" : frameId,
                "main", main ? "1" : "0", "name", name == null ? "" : name, "url", url == null ? "" : url));
    }

    /** Returns the main frame if {@code urlOrOrigin} shares its origin, or {@code null} otherwise (used where CEF supplies only a URL without a frame reference). */
    private Frame mainFrameIfSameOrigin(String urlOrOrigin) {
        String mine = originOf(url);
        String theirs = originOf(urlOrOrigin);
        return !mine.isEmpty() && mine.equals(theirs) ? dom.mainFrame() : null;
    }

    private static String originOf(String text) {
        if (text == null) {
            return "";
        }
        int scheme = text.indexOf("://");
        if (scheme < 0) {
            return "";
        }
        int path = text.indexOf('/', scheme + 3);
        String origin = path < 0 ? text : text.substring(0, path);
        while (origin.endsWith("/")) {
            origin = origin.substring(0, origin.length() - 1);
        }
        return origin;
    }

    private void dispatchEvent(BrowserEvent event) {
        eventSubscriptions.dispatch(event);
        navigation.dispatchFrom(event);
        dispatchTypedEvent(event);
        for (Consumer<BrowserEvent> listener : listeners) {
            try {
                listener.accept(event);
            } catch (RuntimeException e) {
                System.err.println("[vlx-webview] Event listener threw an exception: " + e);
            }
        }
    }

    /**
     * Registers JavaScript code to run in every new document as soon as its JS context is created,
     * before any page scripts execute. Multiple snippets execute in registration order and apply to
     * all frames; call {@link #clearInjections()} to remove them.
     */
    public CompletableFuture<Void> injectJs(String code) {
        injectedJs.add(code);
        return sendInjections();
    }

    /** Registers a CSS stylesheet injected as a {@code <style>} element into {@code <head>} of every new document. */
    public CompletableFuture<Void> injectCss(String css) {
        injectedCss.add(css);
        return sendInjections();
    }

    public CompletableFuture<Void> clearInjections() {
        injectedJs.clear();
        injectedCss.clear();
        return sendInjections();
    }

    /**
     * Waits for updated internal hook scripts to reach the render process (acknowledged by the host
     * after renderer delivery) so any navigation started immediately afterward observes them.
     * Skips blocking when invoked on the control reader thread. Must not be called while holding {@code this} monitor.
     */
    private void awaitInjections(CompletableFuture<Void> sent, String what) {
        if (sent == null) return;
        if (channel.isReaderThread()) {
            sent.exceptionally(e -> {
                System.err.println("[vlx-webview] Failed to deliver " + what + ": " + e);
                return null;
            });
            return;
        }
        try {
            sent.get(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            System.err.println("[vlx-webview] Failed to deliver " + what + ": " + e);
        }
    }

    private CompletableFuture<Void> sendInjections() {
        List<String> hooks = new ArrayList<>();
        for (String hook : new String[] {printHookJs, localStorageHookJs, scriptCloseHookJs, colorHookJs}) {
            if (hook != null) hooks.add(hook);
        }
        BodyWriter writer = new BodyWriter().i32(injectedJs.size() + hooks.size());
        for (String hook : hooks) {
            writer.string(hook);
        }
        for (String code : injectedJs) {
            writer.string(code);
        }
        writer.i32(injectedCss.size());
        for (String css : injectedCss) {
            writer.string(css);
        }
        return send(MessageType.INJECT_CONFIG, writer.toBytes());
    }

    // ---------------------------------------------------------------- Native engine popups

    /** Switches engine-owned browsers to {@code POPUP_POLICY_CREATE} when popup callbacks are attached, or restores {@code BrowserOptions.popupPolicy} when removed. */
    private void popupCallbacksChanged() {
        if (owningEngine == null) return;
        boolean wanted = callbacks.containsKey(io.vlinx.webview.browser.callback.CreatePopupCallback.class)
                || callbacks.containsKey(io.vlinx.webview.browser.callback.OpenPopupCallback.class);
        send(MessageType.SET_POPUP_POLICY, new BodyWriter().u8(wanted ? POPUP_POLICY_CREATE : options.popupPolicy().code()).toBytes())
                .exceptionally(e -> {
                    System.err.println("[vlx-webview] Failed to deliver popup policy: " + e);
                    return null;
                });
    }

    /**
     * Notifies the host when {@code StartNavigationCallback} is attached or removed so the host queries
     * Java before starting navigations. <b>Internal use</b>, called by {@code Navigation}. Ordered ahead
     * of subsequent navigations on the same control channel without needing a synchronous wait.
     */
    public void startNavigationHook(boolean enabled) {
        send(MessageType.START_NAVIGATION_CONFIG, new BodyWriter().u8(enabled ? 1 : 0).toBytes()).exceptionally(e -> {
            System.err.println("[vlx-webview] Failed to deliver start-navigation callback toggle: " + e);
            return null;
        });
    }

    /** Handles a host query asking whether to start or ignore a navigation via {@code StartNavigationCallback} (defaults to starting if unset, null, or on exception). */
    private void onStartNavigationRequest(Message message) {
        var reader = message.reader();
        long request = reader.i64();
        String url = reader.string();
        boolean mainFrame = reader.u8() != 0;
        boolean redirect = reader.u8() != 0;
        callbackThreads.execute(() -> {
            boolean start = true;
            try {
                var callback = navigation.get(io.vlinx.webview.navigation.callback.StartNavigationCallback.class).orElse(null);
                if (callback != null) {
                    var response = callback.on(new io.vlinx.webview.navigation.callback.StartNavigationCallback.Params() {
                        @Override
                        public String url() {
                            return url;
                        }

                        @Override
                        public boolean isRedirect() {
                            return redirect;
                        }

                        @Override
                        public boolean isMainFrame() {
                            return mainFrame;
                        }
                    });
                    start = response == null || response.isStart();
                }
            } catch (RuntimeException e) {
                start = true;
            }
            send(MessageType.START_NAVIGATION_DECISION, new BodyWriter().i64(request).u8(start ? 1 : 0).toBytes());
        });
    }

    private volatile boolean injectCssHooked;

    /** Notifies the host when {@code InjectCssCallback} is attached or removed (no-op if unchanged). */
    private void injectCssCallbackChanged() {
        boolean wanted = callbacks.containsKey(io.vlinx.webview.browser.callback.InjectCssCallback.class);
        if (wanted == injectCssHooked) return;
        injectCssHooked = wanted;
        send(MessageType.INJECT_CSS_CONFIG, new BodyWriter().u8(wanted ? 1 : 0).toBytes()).exceptionally(e -> {
            System.err.println("[vlx-webview] Failed to deliver inject-CSS callback toggle: " + e);
            return null;
        });
    }

    /** Queries {@code InjectCssCallback} on a callback thread for per-frame stylesheet injection (defaults to empty CSS on null or exception). */
    private void onInjectCssRequest(Message message) {
        var reader = message.reader();
        long request = reader.i64();
        String frameId = reader.string();
        boolean mainFrame = reader.u8() != 0;
        String url = reader.string();
        String name = reader.string();
        callbackThreads.execute(() -> {
            String css = "";
            try {
                var callback = get(io.vlinx.webview.browser.callback.InjectCssCallback.class).orElse(null);
                if (callback != null) {
                    io.vlinx.webview.frame.Frame frame = frameOf(frameId, mainFrame, name, url);
                    var response = callback.on(() -> frame);
                    if (response != null) css = response.css();
                }
            } catch (RuntimeException e) {
                css = "";
            }
            send(MessageType.INJECT_CSS_DECISION, new BodyWriter().i64(request).string(css).toBytes());
        });
    }

    /** Matches {@code PopupPolicy::kCreate} on the host. */
    private static final int POPUP_POLICY_CREATE = 2;

    /** Consults {@code CreatePopupCallback} on a callback thread when the host requests popup creation (defaults to creating if unset; host UI thread waits up to 5s). */
    private void onPopupRequest(Message message) {
        var reader = message.reader();
        long request = reader.i64();
        String url = reader.string();
        String name = reader.string();
        callbackThreads.execute(() -> {
            boolean create;
            try {
                var callback = get(io.vlinx.webview.browser.callback.CreatePopupCallback.class).orElse(null);
                if (callback == null) {
                    create = true;
                } else {
                    var response = callback.on(new io.vlinx.webview.browser.callback.CreatePopupCallback.Params() {
                        @Override
                        public String targetUrl() {
                            return url;
                        }

                        @Override
                        public String targetName() {
                            return name;
                        }
                    });
                    create = response != null && response.isCreate();
                }
            } catch (RuntimeException e) {
                create = false;
            }
            send(MessageType.POPUP_DECISION, new BodyWriter().i64(request).u8(create ? 1 : 0).toBytes());
        });
    }

    /** Attaches a newly created host popup as an engine-managed {@link Browser} and delivers it to {@code OpenPopupCallback}. */
    private void onPopupCreated(Message message) {
        var reader = message.reader();
        reader.i64();
        reader.string();   // Host-assigned instance ID; Java allocates its own wrapper ID
        Path shm = Path.of(reader.string());
        Path socket = Path.of(reader.string());
        int width = reader.i32();
        int height = reader.i32();
        int x = reader.i32();
        int y = reader.i32();
        callbackThreads.execute(() -> {
            Browser popup;
            try {
                popup = owningEngine.adoptPopup(this, shm.getParent(), shm, socket, width, height);
            } catch (IOException | RuntimeException e) {
                System.err.println("[vlx-webview] Failed to attach popup browser: " + e);
                return;
            }
            var callback = get(io.vlinx.webview.browser.callback.OpenPopupCallback.class).orElse(null);
            if (callback == null) return;
            io.vlinx.webview.ui.Rect bounds = io.vlinx.webview.ui.Rect.of(x, y, width, height);
            double scale = options.deviceScaleFactor();
            try {
                callback.on(new io.vlinx.webview.browser.callback.OpenPopupCallback.Params() {
                    @Override
                    public Browser popupBrowser() {
                        return popup;
                    }

                    @Override
                    public io.vlinx.webview.ui.Rect initialBounds() {
                        return bounds;
                    }

                    @Override
                    public double scaleFactor() {
                        return scale;
                    }
                });
            } catch (RuntimeException e) {
                System.err.println("[vlx-webview] OpenPopupCallback threw an exception: " + e);
            }
        });
    }

    /** Opener browser that spawned this popup; see {@link #openerBrowser()}. */
    private volatile Browser openerBrowser;

    void openerBrowser(Browser opener) {
        this.openerBrowser = opener;
    }

    /**
     * Returns the browser that opened this popup window, or {@code null} if this browser is not a popup.
     *
     * <p>Used by default UI toolkit popup handlers: in off-screen rendering, "screen coordinates"
     * seen by the page are relative to the opener's viewport, so popup window placement is translated
     * relative to the opener view's screen position.
     */
    public Browser openerBrowser() {
        return openerBrowser;
    }

    /** Options used to construct this browser; inherited when adopting engine popups. */
    BrowserOptions options() {
        return options;
    }

    /**
     * Connects to a popup browser already created by the host (with shared memory and control socket prepared)
     * and registers it under {@code engine}.
     */
    static Browser adoptInEngine(Engine engine, BrowserOptions options, Process process, Path instanceDirectory,
                                 Path shmPath, Path socketPath) throws IOException {
        Browser browser = new Browser(options, instanceDirectory, process, shmPath, socketPath, engine);
        try {
            browser.created.get(options.startupTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            browser.close();
            throw new IOException("Timed out waiting for popup browser to be created", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            browser.close();
            throw new IOException("Interrupted while waiting for popup browser to be created", e);
        }
        return browser;
    }

    /** Opens a URL using the operating system's default external application. Used alongside {@link BrowserEvent.ExternalAppRequested}. */
    public CompletableFuture<Void> openExternalApp(String url) {
        return browserOp(BrowserOp.OPEN_EXTERNAL, url).thenApply(response -> null);
    }

    /**
     * Launches a standalone popup browser instance for a {@code window.open} request reported via
     * {@link BrowserEvent.OpenUrlRequested}, inheriting this instance's host executable, settings,
     * engine options, and custom schemes with the requested URL and dimensions. Requires
     * {@code BrowserOptions.popupPolicy} to be {@link PopupPolicy#REPORT} so the engine does not
     * navigate in place first.
     */
    public Browser openPopup(BrowserEvent.OpenUrlRequested request) throws IOException {
        int width = request.initialBoundsOf().map(io.vlinx.webview.ui.Rect::width).filter(w -> w > 0).orElse(options.width());
        int height = request.initialBoundsOf().map(io.vlinx.webview.ui.Rect::height).filter(h -> h > 0).orElse(options.height());
        BrowserOptions.Builder builder = BrowserOptions.builder()
                .hostExecutable(options.hostExecutable())
                .runtimeDirectory(options.runtimeDirectory())
                .url(request.url())
                .size(width, height)
                .deviceScaleFactor(options.deviceScaleFactor())
                .domTimeout(options.domTimeout())
                .startupTimeout(options.startupTimeout())
                .inheritHostOutput(options.inheritHostOutput())
                .jsObjectName(options.jsObjectName())
                .popupPolicy(options.popupPolicy())
                .sharedTexture(options.sharedTexture())
                .frameRate(options.frameRate())
                .settings(options.settings())
                .engine(options.engine());
        if (options.callbackExecutor() != null) {
            builder.callbackExecutor(options.callbackExecutor());
        }
        for (String scheme : options.customSchemes()) {
            builder.customScheme(scheme);
        }
        return Browser.launch(builder.build());
    }

    private Object wrapJsObject(long handle, String typeName, String json) {
        if (handle != 0) liveJsHandles.add(handle);
        return io.vlinx.webview.js.JsObjects.wrap(jsTransport, handle, typeName, json);
    }

    /** Associates objects returned from {@code frameId} with that frame; an empty string denotes the main frame. */
    private JsValues.ObjectFactory jsObjectsIn(String frameId) {
        if (frameId == null || frameId.isEmpty()) return this::wrapJsObject;
        return (handle, typeName, json) -> {
            if (handle != 0) jsHandleFrames.put(handle, frameId);
            Object object = wrapJsObject(handle, typeName, json);
            io.vlinx.webview.js.JsObjects.bindFrame((io.vlinx.webview.js.JsObject) object, frameId);
            return object;
        };
    }

    /** Retroactively attributes decoded callback arguments to {@code frameId} once the target frame ID is known. */
    private void attributeJsObjects(List<Object> values, String frameId) {
        if (frameId == null || frameId.isEmpty()) return;
        for (Object value : values) {
            if (value instanceof io.vlinx.webview.js.JsObject object && object.id() != 0) {
                jsHandleFrames.put(object.id(), frameId);
                io.vlinx.webview.js.JsObjects.bindFrame(object, frameId);
            }
        }
    }

    private long registerJavaObject(Object object) {
        return javaObjectIds.computeIfAbsent(object, key -> {
            long id = nextJavaObjectId.getAndIncrement();
            javaObjects.put(id, key);
            return id;
        });
    }

    /** Transport bridging {@code JsObject} handles to the host process. */
    private final class JsPipe implements io.vlinx.webview.js.JsTransport {

        @Override
        public CompletableFuture<Object> objectOp(long handle, int op, String name, Object... args) {
            return objectOp(handle, op, name, false, args);
        }

        @Override
        public CompletableFuture<Object> objectOpInline(long handle, int op, String name, Object... args) {
            return objectOp(handle, op, name, true, args);
        }

        private CompletableFuture<Object> objectOp(long handle, int op, String name, boolean inline, Object... args) {
            if (closing.get() || (handle != 0 && !liveJsHandles.contains(handle))) {
                return CompletableFuture.failedFuture(new JsException("JavaScript handle is invalid or browser is closed"));
            }
            String frameId = handle == 0 ? "" : jsHandleFrames.getOrDefault(handle, "");
            if (op == io.vlinx.webview.js.JsObjects.OP_PROMISE_CHAIN && !frameId.isEmpty() && args.length > 0) {
                promiseFrames.put(Long.parseLong(String.valueOf(args[0])), frameId);
            }
            BodyWriter writer = new BodyWriter().i64(handle).u8(op).string(name).i32(args.length);
            try {
                for (Object arg : args) {
                    JsValues.write(writer, arg, Browser.this::registerJavaObject, dom::writeJavaScriptNode);
                }
            } catch (RuntimeException e) {
                return CompletableFuture.failedFuture(e);
            }
            CompletableFuture<Message> responseFuture = inline
                    ? channel.requestInline(MessageType.JS_OBJECT_OP, writer.toBytes())
                    : channel.request(MessageType.JS_OBJECT_OP, writer.toBytes());
            return responseFuture.thenApply(response -> {
                if (response.type() == MessageType.ERROR) {
                    throw new JsException(response.reader().string());
                }
                return JsValues.read(response.reader(), jsObjectsIn(frameId), dom::materializeJavaScriptNode, javaObjects::get);
            });
        }

        @Override
        public void release(long handle) {
            releaseJsHandle(handle).exceptionally(e -> null);
        }

        @Override
        public long subscribePromise(io.vlinx.webview.js.JsPromiseHandler onFulfilled,
                                     io.vlinx.webview.js.JsPromiseHandler onRejected) {
            long id = nextPromiseSubscription.getAndIncrement();
            promiseHandlers.put(id, new io.vlinx.webview.js.JsPromiseHandler[] {onFulfilled, onRejected});
            return id;
        }

        @Override
        public void unsubscribePromise(long subscription) {
            promiseHandlers.remove(subscription);
        }

        @Override
        public boolean isHandleValid(long handle) {
            return !closing.get() && (handle == 0 || liveJsHandles.contains(handle));
        }

        @Override
        public boolean isInjectable(Class<?> type) {
            return JavaMembers.canInject(type);
        }

        @Override
        public boolean isEventThread() {
            return channel.isReaderThread();
        }

        @Override
        public Frame mainFrame() {
            return dom.mainFrame();
        }

        @Override
        public Frame frameOf(String frameId) {
            return frameId.isEmpty() ? dom.mainFrame() : Browser.this.frameOf(frameId, false, "", "");
        }
    }

    /** Handles settlement of a subscribed JavaScript Promise: invokes the matching handler and removes the one-shot subscription. */
    private void handleJsPromise(Message message) {
        var reader = message.reader();
        long subscription = reader.i64();
        boolean fulfilled = reader.u8() != 0;
        Object value = JsValues.read(reader, jsObjectsIn(promiseFrames.remove(subscription)),
                dom::materializeJavaScriptNode, javaObjects::get);
        io.vlinx.webview.js.JsPromiseHandler[] handlers = promiseHandlers.remove(subscription);
        if (handlers == null) {
            return;
        }
        io.vlinx.webview.js.JsPromiseHandler handler = fulfilled ? handlers[0] : handlers[1];
        if (handler == null) {
            return;
        }
        try {
            handler.invoke(value);
        } catch (RuntimeException e) {
            System.err.println("[vlx-webview] Promise callback threw an exception: " + e);
        }
    }

    /**
     * Dispatches an invocation from a JavaScript proxy back onto an exposed Java object:
     * {@code arguments} is {@code [objectId, methodName, args...]}. Invokes only approved public
     * instance members after checking overload ambiguity and lossless numeric conversions.
     */
    private Object callJavaObject(List<Object> arguments) throws Exception {
        if (arguments.size() < 2) {
            throw new IllegalArgumentException("Invalid Java proxy invocation arguments");
        }
        long id = idOf(arguments.get(0));
        String method = String.valueOf(arguments.get(1));
        List<Object> actual = arguments.subList(2, arguments.size());
        Object target = javaObjects.get(id);
        if (target == null) {
            throw new IllegalStateException("Java object with id " + id + " is no longer available");
        }
        // Direct invocation of a JsFunctionCallback exposed as a callable JavaScript function.
        if ("\u0000invoke".equals(method) && target instanceof io.vlinx.webview.js.JsFunctionCallback callback) {
            return callback.invoke(actual.toArray());
        }
        return JavaMembers.invoke(target, method, actual);
    }

    /**
     * Registers a Java function callable from JavaScript as {@code window.<jsObjectName>.<name>(args...)},
     * returning a Promise in JavaScript (asynchronous across two process boundaries).
     *
     * <p>The global bridge object defaults to {@code vlx} and can be customized via
     * {@link BrowserOptions.Builder#jsObjectName(String)} (readable via {@link #jsObjectName()}).
     *
     * <p>Functions may be bound at any time, before or after page loads; lookup occurs when the page
     * invokes the bridge, rejecting the returned Promise if the name is not registered.
     *
     * <p>Callbacks run on the event executor; offload long-running work (see {@link JsFunction}).
     */
    public void bindFunction(String name, JsFunction function) {
        jsFunctions.put(name, function);
    }

    public void unbindFunction(String name) {
        jsFunctions.remove(name);
    }

    /** Name of the global JavaScript bridge object exposed in the page ({@code window.<name>}). */
    public String jsObjectName() {
        return options.jsObjectName();
    }

    /**
     * Releases a JavaScript object handle held in the render process.
     *
     * <p>Navigating to a new document recreates the V8 context and automatically invalidates handles
     * from the previous context; releasing an already-invalidated handle is a safe no-op.
     */
    public CompletableFuture<Void> releaseJsHandle(long handleId) {
        liveJsHandles.remove(handleId);
        jsHandleFrames.remove(handleId);
        return send(MessageType.RELEASE_JS_HANDLE, new BodyWriter().i64(handleId).toBytes());
    }

    /** Developer Tools controller for showing/hiding the inspector window and querying the remote debugging URL. Corresponds to JxBrowser's {@code Browser.devTools()}. */
    public io.vlinx.webview.devtools.DevTools devTools() {
        return devToolsService;
    }

    private final io.vlinx.webview.devtools.DevTools devToolsService = new io.vlinx.webview.devtools.DevTools() {
        @Override
        public Browser browser() {
            return Browser.this;
        }

        @Override
        public Optional<String> remoteDebuggingUrl() {
            DevTools info = awaitSync(devToolsInfo(), "remote debugging port");
            if (!info.enabled()) return Optional.empty();
            try {
                java.net.http.HttpClient client = java.net.http.HttpClient.newBuilder()
                        .connectTimeout(java.time.Duration.ofSeconds(5)).build();
                String list = client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(info.url() + "/json/list"))
                        .timeout(java.time.Duration.ofSeconds(5)).build(), java.net.http.HttpResponse.BodyHandlers.ofString()).body();
                // Locate the page target matching this browser's current URL.
                String current = url();
                for (String target : list.split("\\}\\s*,\\s*\\{")) {
                    if (!target.contains("\"type\": \"page\"") && !target.contains("\"type\":\"page\"")) continue;
                    String targetUrl = jsonField(target, "url");
                    String id = jsonField(target, "id");
                    if (id.isEmpty() || !targetUrl.equals(current)) continue;
                    // Use the host's bundled local DevTools frontend on the same port rather than a remote CDN frontend.
                    String hostPort = info.url().replaceFirst("^https?://", "");
                    return Optional.of(info.url() + "/devtools/inspector.html?ws=" + hostPort + "/devtools/page/" + id);
                }
                return Optional.empty();
            } catch (java.io.IOException e) {
                return Optional.empty();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return Optional.empty();
            }
        }

        @Override
        public void show() {
            awaitSync(showDevTools(), "showDevTools");
        }

        @Override
        public void hide() {
            awaitSync(closeDevTools(), "closeDevTools");
        }
    };

    /** Extracts and unescapes a JSON string field value, or returns an empty string if absent. */
    private static String jsonField(String json, String name) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"" + name + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(json);
        if (!m.find()) return "";
        return m.group(1).replace("\\/", "/").replace("\\\"", "\"").replace("\\\\", "\\");
    }

    /**
     * Queries remote debugging endpoint metadata. If remote debugging was not enabled via
     * {@link BrowserOptions.Builder#devToolsPort(int)}, {@link DevTools#enabled()} is {@code false}.
     */
    public CompletableFuture<DevTools> devToolsInfo() {
        return channel.request(MessageType.DEVTOOLS, new byte[0]).thenApply(response -> {
            requireOk(response);
            var reader = response.reader();
            return new DevTools(reader.i32(), reader.string(), reader.string());
        });
    }

    /**
     * Handles an incoming JavaScript bridge call: looks up the bound function and resolves or rejects
     * the caller's Promise on the page side.
     *
     * <p>Runs on the event thread. Unregistered function names, thrown exceptions, and unserializable
     * return values all reject the JavaScript Promise with an explicit error message.
     */
    private void handleJsCall(Message message) {
        var reader = message.reader();
        long callId = reader.i64();
        String name = reader.string();
        int count = reader.i32();
        List<Object> arguments = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            arguments.add(JsValues.read(reader, this::wrapJsObject, dom::materializeJavaScriptNode, javaObjects::get));
        }

        JsFunction function = JAVA_PROXY_CALL.equals(name) ? this::callJavaObject
                : JAVA_PROMISE_CALL.equals(name) ? this::callPromiseHandler
                : PRINT_CALL.equals(name) ? this::onPagePrint
                : SCRIPT_CLOSE_CALL.equals(name) ? this::onScriptClose
                : SELECT_COLOR_CALL.equals(name) ? this::onSelectColor : jsFunctions.get(name);
        if (function == null) {
            replyJsCall(callId, false, null, "Function " + name + " is not registered on the Java side");
            return;
        }
        Object result;
        try {
            result = function.call(arguments);
        } catch (Throwable e) {
            replyJsCall(callId, false, null, describe(e));
            return;
        }
        if (result instanceof CompletionStage<?> stage) {
            stage.whenComplete((value, error) -> {
                if (error != null) {
                    replyJsCall(callId, false, null, describe(error));
                } else {
                    replyJsCall(callId, true, value, null);
                }
            });
            return;
        }
        replyJsCall(callId, true, result, null);
    }

    /** Parses an ID sent from JavaScript (either a String or a numeric Double). */
    private static long idOf(Object value) {
        return value instanceof Number number ? number.longValue() : Long.parseLong(String.valueOf(value));
    }

    private Object callPromiseHandler(List<Object> arguments) {
        if (arguments.size() < 2) throw new IllegalArgumentException("Incomplete Promise handler arguments");
        long id = idOf(arguments.get(0));
        boolean fulfilled = Boolean.TRUE.equals(arguments.get(1));
        attributeJsObjects(arguments, promiseFrames.remove(id));
        io.vlinx.webview.js.JsPromiseHandler[] handlers = promiseHandlers.remove(id);
        if (handlers == null) throw new IllegalStateException("Promise handler is no longer valid");
        io.vlinx.webview.js.JsPromiseHandler handler = handlers[fulfilled ? 0 : 1];
        if (handler == null) throw new IllegalStateException("Promise handler is absent");
        return handler.invoke(arguments.subList(2, arguments.size()).toArray());
    }

    private void handleJsContextReleased(Message message) {
        var reader = message.reader();
        int handles = reader.i32();
        if (handles < 0 || handles > message.body().length / 8) throw new IllegalArgumentException("Invalid invalidated handle count");
        for (int i = 0; i < handles; i++) {
            long handle = reader.i64();
            liveJsHandles.remove(handle);
            jsHandleFrames.remove(handle);
        }
        int subscriptions = reader.i32();
        if (subscriptions < 0 || subscriptions > message.body().length / 8) throw new IllegalArgumentException("Invalid invalidated subscription count");
        for (int i = 0; i < subscriptions; i++) promiseHandlers.remove(reader.i64());
    }

    private void replyJsCall(long callId, boolean ok, Object value, String error) {
        byte[] encodedValue = null;
        if (ok) {
            try {
                BodyWriter valueWriter = new BodyWriter();
                JsValues.write(valueWriter, value, this::registerJavaObject, dom::writeJavaScriptNode);
                encodedValue = valueWriter.toBytes();
            } catch (RuntimeException e) {
                replyJsCall(callId, false, null, "Failed to serialize return value to JavaScript: " + e.getMessage());
                return;
            }
        }
        BodyWriter writer = new BodyWriter().i64(callId).u8(ok ? 1 : 0);
        if (ok) {
            writer.raw(encodedValue);
        } else {
            writer.string(error);
        }
        // Log delivery failure if the channel is gone (the page's Promise cannot be settled otherwise).
        send(MessageType.JS_CALL_RESULT, writer.toBytes()).exceptionally(e -> {
            System.err.println("[vlx-webview] Failed to send JS call result back to page: " + e);
            return null;
        });
    }

    /**
     * {@link DomTransport} implementation connecting {@link Dom} to the host process.
     *
     * <p>Uses {@code requestInline} so DOM responses complete directly on the control channel's
     * reader thread without queuing behind the callback executor. Synchronous DOM calls can therefore
     * be invoked safely from any thread except the reader thread itself (rejected immediately below).
     */
    private final class DomPipe implements DomTransport {

        @Override
        public String devTools(String method, String paramsJson) {
            return awaitSync(devToolsCall(method, paramsJson), "DevTools " + method);
        }

        @Override
        public byte[] call(byte[] body) {
            if (channel.isReaderThread()) {
                throw new DomThreadException(
                        "Cannot invoke synchronous DOM methods on the control channel reader thread: "
                                + "blocking the thread responsible for reading responses causes a deadlock. "
                                + "Use a dedicated callback executor (the default), or use frame.async(...) / node.async(...).");
            }
            Duration timeout = options.domTimeout();
            try {
                Message response = channel.requestInline(MessageType.DOM_CALL, body)
                        .get(timeout.toMillis(), TimeUnit.MILLISECONDS);
                if (response.type() == MessageType.ERROR) {
                    throw new DomException(response.reader().string());
                }
                return response.body();
            } catch (TimeoutException e) {
                throw new DomException("Timed out waiting " + timeout.toMillis()
                        + " ms for DOM result. The page may be blocked by a long-running script; "
                        + "increase BrowserOptions.domTimeout if needed.", e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new DomException("Interrupted while waiting for DOM result", e);
            } catch (ExecutionException e) {
                Throwable cause = e.getCause() == null ? e : e.getCause();
                throw new DomException("DOM call failed: " + cause, cause);
            }
        }

        @Override
        public void release(byte[] body) {
            // Fire-and-forget: release failures require no caller intervention, and navigating invalidates remaining handles in bulk.
            channel.request(MessageType.DOM_RELEASE, body).exceptionally(e -> null);
        }

        @Override
        public <T> CompletableFuture<T> async(Callable<T> task) {
            ExecutorService pool = domExecutor;
            if (pool == null) {
                synchronized (Browser.this) {
                    pool = domExecutor;
                    if (pool == null) {
                        pool = Executors.newSingleThreadExecutor(runnable -> {
                            Thread thread = new Thread(runnable,
                                    "vlx-" + options.instanceId() + "-DOM");
                            thread.setDaemon(true);
                            return thread;
                        });
                        domExecutor = pool;
                    }
                }
            }
            CompletableFuture<T> future = new io.vlinx.webview.protocol.UiAwareFuture<>();
            pool.execute(() -> {
                try {
                    future.complete(task.call());
                } catch (Throwable e) {
                    future.completeExceptionally(e);
                }
            });
            return future;
        }
    }

    private static String describe(Throwable error) {
        Throwable cause = error instanceof CompletionException && error.getCause() != null
                ? error.getCause()
                : error;
        String message = cause.getMessage();
        String description = message == null || message.isBlank()
                ? cause.getClass().getName()
                : cause.getClass().getName() + ": " + message;
        StackTraceElement[] stack = cause.getStackTrace();
        return stack.length == 0 ? description : description + "\n\tat " + stack[0];
    }

    /**
     * Forwards a control-plane request; passed as a method reference to {@link Dom} during field
     * initialization before {@code channel} is assigned.
     */
    private CompletableFuture<Message> sendOnChannel(int type, byte[] body) {
        return channel.request(type, body);
    }

    private CompletableFuture<Void> send(int type, byte[] body) {
        return channel.request(type, body).thenAccept(Browser::requireOk);
    }

    private static void requireOk(Message response) {
        if (response.type() == MessageType.ERROR) {
            throw new CompletionException(new IOException("Host error: " + response.reader().string()));
        }
    }

    private void handleEvent(Message message) {
        BrowserEvent event = switch (message.type()) {
            case MessageType.BROWSER_CREATED -> {
                created.complete(null);
                yield new BrowserEvent.BrowserCreated();
            }
            case MessageType.INJECT_CSS_REQUEST -> {
                onInjectCssRequest(message);
                yield null;
            }
            case MessageType.START_NAVIGATION_REQUEST -> {
                onStartNavigationRequest(message);
                yield null;
            }
            case MessageType.POPUP_REQUEST -> {
                onPopupRequest(message);
                yield null;
            }
            case MessageType.POPUP_CREATED -> {
                onPopupCreated(message);
                yield null;
            }
            case MessageType.LOAD_START -> {
                var reader = message.reader();
                String startUrl = reader.string();
                Frame startFrame = frameOf(reader.string(), reader.u8() != 0, reader.string(), startUrl);
                if (startFrame.isMainFrame()) {
                    dispatchEvent(new BrowserEvent.FrameLoadStarted(startFrame, startUrl));
                    yield new BrowserEvent.LoadStarted(startUrl);
                }
                yield new BrowserEvent.FrameLoadStarted(startFrame, startUrl);
            }
            case MessageType.LOAD_END -> {
                var reader = message.reader();
                String endUrl = reader.string();
                int status = reader.i32();
                Frame endFrame = frameOf(reader.string(), reader.u8() != 0, reader.string(), endUrl);
                if (endFrame.isMainFrame()) {
                    // When CEF finishes loading its internal error page, it omits an AddressChange event; synthesize one from failedMainUrl.
                    if (endUrl.equals(failedMainUrl)) {
                        errorPageUrls.add(endUrl);
                    } else {
                        errorPageUrls.remove(endUrl);
                    }
                    if (endUrl.equals(failedMainUrl)) {
                        failedMainUrl = null;
                        if (!endUrl.equals(url)) {
                            url = endUrl;
                            dispatchEvent(new BrowserEvent.AddressChanged(endUrl));
                        }
                    }
                    dispatchEvent(new BrowserEvent.FrameLoadFinished(endFrame, endUrl, status));
                    yield new BrowserEvent.LoadFinished(endUrl, status);
                }
                yield new BrowserEvent.FrameLoadFinished(endFrame, endUrl, status);
            }
            case MessageType.FRAME_DOCUMENT_LOADED -> {
                var reader = message.reader();
                String frameId = reader.string();
                boolean main = reader.u8() != 0;
                String docUrl = reader.string();
                yield new BrowserEvent.FrameDocumentLoadFinished(frameOf(frameId, main, "", docUrl), docUrl);
            }
            case MessageType.NAVIGATION_STARTED -> {
                var reader = message.reader();
                String navUrl = reader.string();
                String frameId = reader.string();
                boolean main = reader.u8() != 0;
                yield new BrowserEvent.NavigationStarted(navUrl, frameOf(frameId, main, "", navUrl), main,
                        reader.u8() != 0, reader.u8() != 0, reader.u8() != 0);
            }
            case MessageType.NAVIGATION_FINISHED -> {
                var reader = message.reader();
                String navUrl = reader.string();
                String frameId = reader.string();
                boolean main = reader.u8() != 0;
                yield new BrowserEvent.NavigationFinished(navUrl, frameOf(frameId, main, "", navUrl), main,
                        reader.u8() != 0, reader.u8() != 0, reader.u8() != 0, reader.u8() != 0, reader.i32());
            }
            case MessageType.NAVIGATION_STOPPED -> new BrowserEvent.NavigationStopped(message.reader().string());
            case MessageType.MEDIA_ACCESS -> {
                var reader = message.reader();
                boolean video = reader.u8() != 0;
                boolean audio = reader.u8() != 0;
                if (video != videoAccess) {
                    dispatchEvent(video ? new BrowserEvent.MediaStreamCaptureStarted(MediaStreamType.VIDEO)
                            : new BrowserEvent.MediaStreamCaptureStopped(MediaStreamType.VIDEO));
                    videoAccess = video;
                }
                if (audio != audioAccess) {
                    audioAccess = audio;
                    yield audio ? new BrowserEvent.MediaStreamCaptureStarted(MediaStreamType.AUDIO)
                            : new BrowserEvent.MediaStreamCaptureStopped(MediaStreamType.AUDIO);
                }
                yield null;
            }
            case MessageType.CONTENTS_BOUNDS -> {
                var reader = message.reader();
                yield new BrowserEvent.UpdateBoundsRequested(io.vlinx.webview.ui.Rect.of(reader.i32(), reader.i32(),
                        reader.i32(), reader.i32()), options.deviceScaleFactor());
            }
            case MessageType.EXTERNAL_APP -> {
                var reader = message.reader();
                String appUrl = reader.string();
                String frameId = reader.string();
                boolean main = reader.u8() != 0;
                String origin = reader.string();
                String appName = reader.string();
                String scheme = appUrl.contains(":") ? appUrl.substring(0, appUrl.indexOf(':')) : appUrl;
                // Match Chromium's English confirmation prompt text (IDS_EXTERNAL_PROTOCOL_*), falling back to the scheme name if the app name is unknown.
                String app = appName.isEmpty() ? scheme : appName;
                String title = "Open " + app + "?";
                String text = origin.isEmpty() ? "A website wants to open this application."
                        : origin + " wants to open this application.";
                askOpenExternalApp(appUrl, title, text, "Open " + app, "Cancel");
                yield new BrowserEvent.ExternalAppRequested(appUrl, frameOf(frameId, main, "", ""),
                        title, text, "Open " + app, "Cancel");
            }
            case MessageType.HOST_EXITING -> {
                String reason = message.reader().string();
                if ("beforeunload-close-approved".equals(reason) || "closed-by-page".equals(reason)) {
                    // DoClose confirmed beforeunload approval, or the page closed itself (e.g. window.close() in a popup); run blocking cleanup asynchronously.
                    CompletableFuture.runAsync(this::close);
                }
                yield new BrowserEvent.HostExiting(reason);
            }
            case MessageType.IME_COMPOSITION_RANGE -> {
                var reader = message.reader();
                TextRange selection = new TextRange(reader.i32(), reader.i32());
                int count = reader.i32();
                List<Rectangle> bounds = new ArrayList<>(Math.max(0, count));
                for (int i = 0; i < count; i++) {
                    bounds.add(new Rectangle(reader.i32(), reader.i32(), reader.i32(), reader.i32()));
                }
                yield new BrowserEvent.ImeCompositionRangeChanged(
                        new CompositionRange(selection, bounds));
            }
            case MessageType.JS_CALL -> {
                handleJsCall(message);
                yield null;
            }
            case MessageType.CALLBACK_INVALIDATED -> {
                var reader = message.reader();
                int service = reader.u8();
                long id = reader.i64();
                switch (service) {
                    case 1 -> jsDialogs.invalidateRequest(id);
                    case 2 -> permissions.invalidateRequest(id);
                    case 3 -> downloads.invalidateRequest(id);
                    case 4 -> network.invalidateAuthRequest(id);
                    default -> throw new IllegalArgumentException("Unknown callback service id");
                }
                yield null;
            }
            case MessageType.JS_CONTEXT_RELEASED -> {
                handleJsContextReleased(message);
                yield null;
            }
            case MessageType.JS_PROMISE -> {
                handleJsPromise(message);
                yield null;
            }
            case MessageType.CAST_SINKS, MessageType.CAST_ROUTES, MessageType.CAST_ROUTE_STATE -> {
                mediaCasting.onEvent(message);
                yield null;
            }
            case MessageType.LOAD_ERROR -> {
                var reader = message.reader();
                String failedUrl = reader.string();
                int errorCode = reader.i32();
                String errorText = reader.string();
                Frame failedFrame = frameOf(reader.string(), reader.u8() != 0, reader.string(), failedUrl);
                if (failedFrame.isMainFrame()) {
                    // CEF subsequently commits its internal error page without firing AddressChange; record failedUrl for LOAD_END.
                    failedMainUrl = errorCode == -3 ? null : failedUrl;
                    dispatchEvent(new BrowserEvent.FrameLoadFailed(failedFrame, failedUrl, errorCode, errorText));
                    yield new BrowserEvent.LoadFailed(failedUrl, errorCode, errorText);
                }
                yield new BrowserEvent.FrameLoadFailed(failedFrame, failedUrl, errorCode, errorText);
            }
            case MessageType.LOADING_STATE -> {
                var reader = message.reader();
                loading = reader.u8() != 0;
                canGoBack = reader.u8() != 0;
                canGoForward = reader.u8() != 0;
                yield new BrowserEvent.LoadingStateChanged(loading, canGoBack, canGoForward);
            }
            case MessageType.TITLE_CHANGE -> {
                title = message.reader().string();
                yield new BrowserEvent.TitleChanged(title);
            }
            case MessageType.ADDRESS_CHANGE -> {
                url = message.reader().string();
                yield new BrowserEvent.AddressChanged(url);
            }
            case MessageType.CURSOR_CHANGE ->
                    new BrowserEvent.CursorChanged(CursorType.fromCode(message.reader().i32()));
            case MessageType.POPUP_SHOW -> {
                boolean visible = message.reader().u8() != 0;
                PopupLayer current = popup;
                popup = new PopupLayer(current.frames(), current.bounds(), visible);
                yield new BrowserEvent.PopupVisibilityChanged(visible);
            }
            case MessageType.POPUP_SIZE -> adoptPopupRegion(message);
            case MessageType.CONTEXT_MENU -> {
                var reader = message.reader();
                int menuX = reader.i32();
                int menuY = reader.i32();
                int menuTypeFlags = reader.i32();
                String menuLinkUrl = reader.string();
                String menuSourceUrl = reader.string();
                String menuPageUrl = reader.string();
                String menuFrameUrl = reader.string();
                String menuSelection = reader.string();
                String menuTitle = reader.string();
                ContextMenuParams.MediaType menuMediaType =
                        ContextMenuParams.MediaType.fromCode(reader.i32());
                int menuMediaFlags = reader.i32();
                int menuEditFlags = reader.i32();
                boolean menuEditable = reader.u8() != 0;
                boolean menuHasImage = reader.u8() != 0;
                String misspelled = reader.string();
                int suggestionCount = reader.i32();
                List<String> suggestions = new ArrayList<>(Math.max(0, suggestionCount));
                for (int i = 0; i < suggestionCount; i++) {
                    suggestions.add(reader.string());
                }
                String menuFrameId = reader.string();
                boolean menuMainFrame = reader.u8() != 0;
                String menuCharset = reader.string();
                String menuLinkText = reader.string();
                String addToDictionary = reader.string();
                ContextMenuParams menuParams = new ContextMenuParams(
                        menuX, menuY, menuTypeFlags, menuLinkUrl, menuSourceUrl,
                        menuPageUrl, menuFrameUrl, menuSelection, menuTitle,
                        menuMediaType, menuMediaFlags, menuEditFlags,
                        menuEditable, menuHasImage, misspelled, suggestions,
                        menuFrameId.isEmpty() ? null : frameOf(menuFrameId, menuMainFrame, "", menuFrameUrl),
                        menuMainFrame, menuCharset, menuLinkText, addToDictionary);
                // CONTEXT_MENU_MODEL arrives immediately afterward; cache menuParams for ShowContextMenuCallback.
                lastContextMenuParams = menuParams;
                yield new BrowserEvent.ContextMenuRequested(menuParams);
            }
            case MessageType.AUTOFILL_SUGGESTIONS -> {
                var reader = message.reader();
                int sx = reader.i32();
                int sy = reader.i32();
                int sw = reader.i32();
                int sh = reader.i32();
                int count = reader.i32();
                List<Suggestion> items = new ArrayList<>(Math.max(0, count));
                for (int i = 0; i < count; i++) {
                    int fields = reader.i32();
                    String text = "";
                    String label = "";
                    String secondary = "";
                    boolean acceptable = false;
                    for (int f = 0; f < fields; f++) {
                        String key = reader.string();
                        String value = reader.string();
                        switch (key) {
                            case "text" -> text = value;
                            case "label" -> label = value;
                            case "secondary_text" -> secondary = value;
                            case "acceptable" -> acceptable = "true".equals(value);
                            default -> { }
                        }
                    }
                    items.add(new Suggestion(text, label, secondary, acceptable));
                }
                yield new BrowserEvent.AutofillSuggestionsShown(items, sx, sy, sw, sh);
            }
            case MessageType.AUTOFILL_SUGGESTIONS_HIDDEN ->
                    new BrowserEvent.AutofillSuggestionsHidden();
            case MessageType.OPEN_URL -> {
                var reader = message.reader();
                String openUrl = reader.string();
                String openFrameName = reader.string();
                int disposition = reader.i32();
                boolean gesture = reader.u8() != 0;
                boolean navigated = reader.u8() != 0;
                int px = reader.i32(); boolean pxSet = reader.u8() != 0;
                int py = reader.i32(); boolean pySet = reader.u8() != 0;
                int pw = reader.i32(); boolean pwSet = reader.u8() != 0;
                int ph = reader.i32(); boolean phSet = reader.u8() != 0;
                io.vlinx.webview.ui.Rect bounds = (pxSet || pySet || pwSet || phSet)
                        ? io.vlinx.webview.ui.Rect.of(pxSet ? px : 0, pySet ? py : 0,
                                pwSet ? pw : options.width(), phSet ? ph : options.height())
                        : null;
                yield new BrowserEvent.OpenUrlRequested(openUrl, openFrameName, disposition, gesture, navigated,
                        bounds, options.deviceScaleFactor());
            }
            case MessageType.FILE_DIALOG -> {
                var reader = message.reader();
                long dialogId = reader.i64();
                int modeCode = reader.i32();
                if (modeCode < 0 || modeCode >= FileDialogRequest.Mode.values().length) {
                    throw new io.vlinx.webview.protocol.ProtocolException("Invalid file dialog mode");
                }
                FileDialogRequest.Mode mode = FileDialogRequest.Mode.fromCode(modeCode);
                String dialogTitle = reader.string();
                String defaultPath = reader.string();
                int filterCount = reader.i32();
                if (filterCount < 0 || filterCount > 4096) {
                    throw new io.vlinx.webview.protocol.ProtocolException("Invalid file dialog filter count");
                }
                List<FileDialogRequest.Filter> filters = new ArrayList<>(filterCount);
                for (int i = 0; i < filterCount; i++) {
                    filters.add(new FileDialogRequest.Filter(
                            reader.string(), reader.string(), reader.string()));
                }
                FileDialogRequest request = new FileDialogRequest(
                        dialogId, mode, dialogTitle, defaultPath, filters);
                fileDialogs.dispatch(request);
                yield new BrowserEvent.FileDialogRequested(request);
            }
            case MessageType.FILE_DIALOG_CLOSED -> {
                var reader = message.reader();
                long dialogId = reader.i64();
                BrowserEvent.FileDialogCloseReason reason = BrowserEvent.FileDialogCloseReason.fromCode(reader.u8());
                fileDialogs.invalidate(dialogId);
                yield new BrowserEvent.FileDialogClosed(dialogId, reason);
            }
            case MessageType.SCHEME_REQUEST -> {
                var peek = message.reader();
                peek.i64();
                String scheme = peek.string();
                if (network.handlesScheme(scheme)) {
                    network.onSchemeRequest(message);
                } else {
                    handleSchemeRequest(message);
                }
                yield null;
            }
            case MessageType.NET_REQUEST_STARTED, MessageType.NET_RESPONSE_STARTED,
                 MessageType.NET_REQUEST_REDIRECTED, MessageType.NET_REQUEST_COMPLETED,
                 MessageType.NET_RESPONSE_BYTES, MessageType.NET_INTERCEPT,
                 MessageType.NET_AUTH, MessageType.NET_COOKIE_ACCESS, MessageType.NET_CERT_ERROR,
                 MessageType.NET_CLIENT_CERT, MessageType.NET_REWRITE -> {
                network.onEvent(message);
                yield null;
            }
            case MessageType.FAVICON_CHANGED -> {
                var reader = message.reader();
                int count = reader.i32();
                List<String> urls = new ArrayList<>(count);
                for (int i = 0; i < count; i++) {
                    urls.add(reader.string());
                }
                yield new BrowserEvent.FaviconChanged(List.copyOf(urls));
            }
            case MessageType.CONSOLE_MESSAGE -> {
                var reader = message.reader();
                yield new BrowserEvent.ConsoleMessageReceived(
                        BrowserEvent.ConsoleLevel.fromCode(reader.i32()),
                        reader.string(), reader.string(), reader.i32());
            }
            case MessageType.STATUS_MESSAGE ->
                    new BrowserEvent.StatusChanged(message.reader().string());
            case MessageType.LOAD_PROGRESS ->
                    new BrowserEvent.LoadProgressChanged(message.reader().f64());
            case MessageType.RENDER_PROCESS -> {
                var reader = message.reader();
                yield BrowserEvent.RenderProcessChanged.fromHostBody(reader);
            }
            case MessageType.FRAME_CHANGED -> {
                var reader = message.reader();
                yield new BrowserEvent.FrameChanged(
                        BrowserEvent.FrameChange.fromCode(reader.i32()),
                        reader.string(), reader.string(), reader.string(),
                        reader.u8() != 0, reader.string());
            }
            case MessageType.FOCUS_CHANGED -> {
                var reader = message.reader();
                yield new BrowserEvent.FocusChanged(
                        BrowserEvent.FocusChange.fromCode(reader.i32()), reader.u8() != 0);
            }
            case MessageType.JS_DIALOG -> {
                jsDialogs.onEvent(message);
                yield null;
            }
            case MessageType.DOWNLOAD_STARTED, MessageType.DOWNLOAD_UPDATED -> {
                downloads.onEvent(message);
                yield null;
            }
            case MessageType.CAPTURE_REQUEST, MessageType.CAPTURE_STARTED,
                 MessageType.CAPTURE_STOPPED -> {
                screenCapture.onEvent(message);
                yield null;
            }
            case MessageType.CONTEXT_MENU_MODEL -> {
                contextMenu.onEvent(message);
                yield null;
            }
            case MessageType.CONTEXT_MENU_CLOSED -> {
                var reader = message.reader();
                long id = reader.i64(), generation = reader.i64();
                var reason = BrowserEvent.ContextMenuCloseReason.fromCode(reader.u8());
                if (id <= 0 || generation <= 0 || reader.remaining() != 0) {
                    throw new io.vlinx.webview.protocol.ProtocolException("Invalid context menu invalidation identity");
                }
                contextMenu.invalidate(id, generation);
                yield new BrowserEvent.ContextMenuClosed(id, generation, reason);
            }
            case MessageType.AUDIO_STATE -> {
                audio.onEvent(message);
                yield null;
            }
            case MessageType.ZOOM_CHANGED -> {
                zoom.onEvent(message);
                yield null;
            }
            case MessageType.FIND_RESULT -> {
                textFinder.onEvent(message);
                yield null;
            }
            case MessageType.FULLSCREEN_CHANGED -> {
                fullScreen.onEvent(message);
                yield null;
            }
            case MessageType.PERMISSION_REQUEST -> {
                permissions.onEvent(message);
                yield null;
            }
            case MessageType.DOM_EVENT -> {
                dom.onEvent(message.reader());
                yield null;
            }
            case MessageType.DOM_INVALIDATED -> {
                // Invalidate all Node handles belonging to a destroyed page context so subsequent calls fail with an explicit navigation error.
                dom.onContextGone(message.reader().i64());
                yield null;
            }
            default -> null;
        };
        if (event != null) {
            fire(event);
        }
    }

    /**
     * Handles popup overlay shared-memory reallocation or bounds changes.
     *
     * <p>Follows the same swap-then-close pattern as the main frame buffer, except popup dimensions
     * are dictated directly by CEF without negotiation. If the region filename is unchanged (e.g.
     * scrolling while a dropdown is open), only the bounds are updated without remapping.
     */
    private BrowserEvent adoptPopupRegion(Message message) {
        var reader = message.reader();
        String region = reader.string();
        int physicalWidth = reader.i32();
        int physicalHeight = reader.i32();
        Rectangle bounds = new Rectangle(reader.i32(), reader.i32(), reader.i32(), reader.i32());

        // Reject region names containing path separators so a faulty host cannot direct Java to map arbitrary files.
        if (region.isBlank() || region.contains("/") || region.contains("\\")
                || region.equals(".") || region.equals("..")) {
            System.err.println("[vlx-webview] Host returned an invalid popup region identifier: " + region);
            return null;
        }

        PopupLayer current = popup;
        FrameBuffer existing = current.frames();
        if (existing != null && existing.file().getFileName().toString().equals(region)) {
            popup = new PopupLayer(existing, bounds, current.visible());
            return new BrowserEvent.PopupBoundsChanged(bounds);
        }

        FrameBuffer next;
        try {
            // Popup logical dimensions come directly from bounds (already in DIP), paired with the current scale factor.
            next = FrameBuffer.open(frameDirectory.resolve(region), physicalWidth, physicalHeight,
                    bounds.width, bounds.height, frames.scalePermille());
        } catch (IOException e) {
            System.err.println("[vlx-webview] Failed to map popup region: " + region + ", " + e);
            return null;
        }
        popup = new PopupLayer(next, bounds, current.visible());
        // Close the old buffer only after swapping so readers always observe a complete buffer.
        if (existing != null) {
            existing.close();
        }
        return new BrowserEvent.PopupBoundsChanged(bounds);
    }

    /**
     * Dispatches a custom-scheme request from the page to its bound {@link SchemeHandler} and sends back the response.
     *
     * <p>Runs on the event thread (avoid blocking work). Missing handlers, {@code null} responses,
     * and uncaught exceptions all produce a {@code 404} reply so page requests never hang.
     */
    private void handleSchemeRequest(Message message) {
        var reader = message.reader();
        long requestId = reader.i64();
        String scheme = reader.string();
        String requestUrl = reader.string();
        String method = reader.string();
        int headerCount = reader.i32();
        Map<String, List<String>> headers = new LinkedHashMap<>();
        for (int i = 0; i < headerCount; i++) {
            String name = reader.string();
            String value = reader.string();
            headers.computeIfAbsent(name, ignored -> new ArrayList<>()).add(value);
        }
        byte[] body = reader.bytes();

        SchemeHandler handler = schemeHandlers.get(scheme);
        SchemeResponse response = null;
        if (handler != null) {
            try {
                response = handler.handle(
                        new SchemeRequest(scheme, requestUrl, method, headers, body));
            } catch (RuntimeException e) {
                System.err.println("[vlx-webview] Custom scheme handler threw an exception for " + requestUrl + ": " + e);
            }
        }
        replySchemeRequest(requestId, response);
    }

    private void replySchemeRequest(long requestId, SchemeResponse response) {
        BodyWriter writer = new BodyWriter().i64(requestId);
        if (response == null) {
            // handled=0 instructs the host to return 404; remaining wire fields still occupy their slots.
            writer.u8(0).i32(404).string("text/plain").i32(0).bytes(new byte[0]).i64(0);
        } else {
            writer.u8(1).i32(response.status()).string(response.mimeType());
            writer.i32(response.headers().size());
            for (Map.Entry<String, String> header : response.headers().entrySet()) {
                writer.string(header.getKey()).string(header.getValue());
            }
            writer.bytes(response.body()).i64(0);
        }
        send(MessageType.SCHEME_RESPONSE, writer.toBytes()).exceptionally(e -> {
            System.err.println("[vlx-webview] Failed to send custom scheme response: " + e);
            return null;
        });
    }

    private void closeAsyncCallbacks() {
        if (jsDialogs != null) jsDialogs.close();
        callbackThreads.shutdown();
        if (fileDialogs != null) fileDialogs.close();
        if (contextMenu != null) contextMenu.close();
        if (permissions != null) permissions.close();
        if (downloads != null) downloads.close();
        if (network != null) network.closeCallbacks();
    }

    /**
     * Reports unexpected host termination (triggered once by whichever of channel disconnect or
     * process exit arrives first; suppressed during explicit {@link #close()}).
     */
    private void reportTermination(BrowserEvent.Signal signal) {
        if (!closing.get()) {
            retainRuntimeDiagnostic.set(true);
            runtimeTerminationSignal = signal.name();
            writeRuntimeDiagnostic("TERMINATION_OBSERVED");
        }
        if (closing.get() || !terminationReported.compareAndSet(false, true)) {
            return;
        }
        closingListeners.begin();
        closeAsyncCallbacks();
        promiseHandlers.clear();
        promiseFrames.clear();
        liveJsHandles.clear();
        jsHandleFrames.clear();
        javaObjects.clear();
        javaObjectIds.clear();
        Integer exitCode = process.isAlive() ? null : process.exitValue();
        fire(new BrowserEvent.HostTerminated(signal, exitCode));
        eventSubscriptions.close();
        fireBrowserClosed();
    }

    /** Translates internal {@link BrowserEvent}s into JxBrowser-style {@code browser.event} notifications when applicable. */
    private void dispatchTypedEvent(BrowserEvent event) {
        io.vlinx.webview.browser.event.BrowserEvent typed;
        if (event instanceof BrowserEvent.TitleChanged e) {
            typed = new TypedTitleChanged(this, e.title());
        } else if (event instanceof BrowserEvent.StatusChanged e) {
            typed = new TypedStatusChanged(this, e.statusText() == null ? "" : e.statusText());
        } else if (event instanceof BrowserEvent.ConsoleMessageReceived e) {
            io.vlinx.webview.js.ConsoleMessageLevel level = switch (e.level()) {
                case VERBOSE -> io.vlinx.webview.js.ConsoleMessageLevel.DEBUG;
                case WARNING -> io.vlinx.webview.js.ConsoleMessageLevel.WARNING;
                case ERROR, FATAL -> io.vlinx.webview.js.ConsoleMessageLevel.LEVEL_ERROR;
                default -> io.vlinx.webview.js.ConsoleMessageLevel.LOG;
            };
            typed = new TypedConsoleMessageReceived(this, new TypedConsoleMessage(level, e.message(), e.line(), e.source()));
        } else if (event instanceof BrowserEvent.FrameChanged e && e.change() == BrowserEvent.FrameChange.CREATED) {
            typed = new TypedFrameCreated(this, frameOf(e.frameId(), e.mainFrame(), e.name(), e.url()));
        } else if (event instanceof BrowserEvent.FrameChanged e && e.change() == BrowserEvent.FrameChange.DELETED) {
            typed = new TypedFrameDeleted(this, frameOf(e.frameId(), e.mainFrame(), e.name(), e.url()));
        } else if (event instanceof BrowserEvent.MediaStreamCaptureStarted e) {
            typed = new TypedCaptureStarted(this, e.mediaStreamType());
        } else if (event instanceof BrowserEvent.MediaStreamCaptureStopped e) {
            typed = new TypedCaptureStopped(this, e.mediaStreamType());
        } else if (event instanceof BrowserEvent.FocusChanged e && e.change() == BrowserEvent.FocusChange.REQUESTED) {
            typed = new TypedFocusRequested(this);
        } else if (event instanceof BrowserEvent.FocusChanged e && e.change() == BrowserEvent.FocusChange.GAINED) {
            typed = new TypedFocusGained(this);
        } else if (event instanceof BrowserEvent.FocusChanged e && e.change() == BrowserEvent.FocusChange.BLURRED) {
            typed = new TypedFocusLost(this);
        } else if (event instanceof BrowserEvent.FaviconChanged e) {
            dispatchFaviconChanged(e);
            return;
        } else if (event instanceof BrowserEvent.RenderProcessChanged e && e.state() == BrowserEvent.RenderProcessState.STARTED) {
            typed = new TypedRenderProcessStarted(this);
        } else if (event instanceof BrowserEvent.RenderProcessChanged e && e.state() == BrowserEvent.RenderProcessState.UNRESPONSIVE) {
            typed = new TypedUnresponsive(this);
        } else if (event instanceof BrowserEvent.RenderProcessChanged e && e.state() == BrowserEvent.RenderProcessState.RESPONSIVE) {
            typed = new TypedResponsive(this);
        } else if (event instanceof BrowserEvent.RenderProcessChanged e && e.state() == BrowserEvent.RenderProcessState.TERMINATED) {
            io.vlinx.webview.browser.event.TerminationStatus status = switch (e.status()) {
                case NORMAL_TERMINATION, NORMAL -> io.vlinx.webview.browser.event.TerminationStatus.NORMAL_TERMINATION;
                case PROCESS_WAS_KILLED -> io.vlinx.webview.browser.event.TerminationStatus.PROCESS_WAS_KILLED;
                case PROCESS_CRASHED -> io.vlinx.webview.browser.event.TerminationStatus.PROCESS_CRASHED;
                case STILL_RUNNING -> io.vlinx.webview.browser.event.TerminationStatus.STILL_RUNNING;
                case LAUNCH_FAILED -> io.vlinx.webview.browser.event.TerminationStatus.LAUNCH_FAILED;
                case OOM, OUT_OF_MEMORY -> io.vlinx.webview.browser.event.TerminationStatus.OOM;
                // Map unrecognized CEF termination status codes to ABNORMAL_TERMINATION.
                default -> io.vlinx.webview.browser.event.TerminationStatus.ABNORMAL_TERMINATION;
            };
            typed = new TypedRenderProcessTerminated(this, e.errorCode(), status);
        } else {
            return;
        }
        typedEventSubscriptions.dispatch(typed);
    }

    /**
     * Downloads the updated icon when favicon URLs change and dispatches the JxBrowser-style
     * {@code FaviconChanged} event (carrying the decoded bitmap) once fetched. Skips dispatch when
     * no icon URLs are declared, download yields an empty bitmap, the browser closes, or a newer
     * favicon generation supersedes this one.
     */
    private void dispatchFaviconChanged(BrowserEvent.FaviconChanged event) {
        long generation = faviconGeneration.incrementAndGet();
        if (event.iconUrls().isEmpty()
                || !typedEventSubscriptions.hasObserverFor(io.vlinx.webview.browser.event.FaviconChanged.class)) return;
        faviconAsync().whenComplete((bitmap, error) -> {
            if (error != null || bitmap == null || bitmap.width() <= 0) return;
            callbackExecutor.execute(() -> {
                if (generation != faviconGeneration.get() || !isAlive()) return;
                typedEventSubscriptions.dispatch(new TypedFaviconChanged(this, bitmap));
            });
        });
    }

    /** Monotonic counter tracking the latest favicon URL change generation. */
    private final java.util.concurrent.atomic.AtomicLong faviconGeneration = new java.util.concurrent.atomic.AtomicLong();

    private record TypedFaviconChanged(Browser browser, io.vlinx.webview.ui.Bitmap favicon)
            implements io.vlinx.webview.browser.event.FaviconChanged { }

    private record TypedFocusRequested(Browser browser) implements io.vlinx.webview.browser.event.FocusRequested { }

    private record TypedFocusGained(Browser browser) implements io.vlinx.webview.browser.event.FocusGained { }

    private record TypedFocusLost(Browser browser) implements io.vlinx.webview.browser.event.FocusLost { }

    private record TypedRenderProcessStarted(Browser browser) implements io.vlinx.webview.browser.event.RenderProcessStarted { }

    private record TypedTitleChanged(Browser browser, String title) implements io.vlinx.webview.browser.event.TitleChanged { }

    private record TypedRenderProcessTerminated(Browser browser, int exitCode, io.vlinx.webview.browser.event.TerminationStatus status)
            implements io.vlinx.webview.browser.event.RenderProcessTerminated { }

    private record TypedStatusChanged(Browser browser, String statusText) implements io.vlinx.webview.browser.event.StatusChanged { }

    private record TypedConsoleMessage(io.vlinx.webview.js.ConsoleMessageLevel level, String message, int lineNumber, String source)
            implements io.vlinx.webview.js.ConsoleMessage { }

    private record TypedConsoleMessageReceived(Browser browser, io.vlinx.webview.js.ConsoleMessage consoleMessage)
            implements io.vlinx.webview.browser.event.ConsoleMessageReceived { }

    private record TypedFrameCreated(Browser browser, Frame frame) implements io.vlinx.webview.browser.event.FrameCreated { }

    private record TypedFrameDeleted(Browser browser, Frame frame) implements io.vlinx.webview.browser.event.FrameDeleted { }

    private record TypedCaptureStarted(Browser browser, MediaStreamType mediaStreamType)
            implements io.vlinx.webview.browser.event.MediaStreamCaptureStarted { }

    private record TypedCaptureStopped(Browser browser, MediaStreamType mediaStreamType)
            implements io.vlinx.webview.browser.event.MediaStreamCaptureStopped { }

    private record TypedUnresponsive(Browser browser) implements io.vlinx.webview.browser.event.BrowserBecameUnresponsive { }

    private record TypedResponsive(Browser browser) implements io.vlinx.webview.browser.event.BrowserBecameResponsive { }

    private void fire(BrowserEvent event) {
        eventSubscriptions.dispatch(event);
        navigation.dispatchFrom(event);
        dispatchTypedEvent(event);
        for (Consumer<BrowserEvent> listener : listeners) {
            try {
                listener.accept(event);
            } catch (RuntimeException e) {
                // Isolate listener exceptions so other listeners and the event thread continue unaffected.
                System.err.println("[vlx-webview] Event listener threw an exception: " + e);
            }
        }
    }

    /**
     * Closes this browser according to {@code options}. Corresponds to JxBrowser's
     * {@code Browser.close(CloseOptions)}.
     *
     * <p>When {@link CloseOptions#fireBeforeUnload()} is {@code true}, runs the page's
     * {@code beforeunload} handler first: if the page prompts for confirmation, the decision is
     * routed through {@link #jsDialogs()} (or {@code BeforeUnloadCallback}); if no dialog handler
     * is installed, closing proceeds automatically.
     *
     * <p>Returns after submitting the close request without blocking for dialog completion. If the
     * user chooses to stay on the page, the browser and UI callback registrations remain active;
     * closing notifications and runtime directory cleanup run only once the engine approves closing.
     */
    public void close(CloseOptions options) {
        if (options != null && options.fireBeforeUnload() && isAlive()) {
            browserOp(BrowserOp.CLOSE_WITH_BEFORE_UNLOAD, "").exceptionally(error -> {
                io.vlinx.webview.logging.Logger.warn("event=beforeunload_close_request status=FAILED", error);
                return null;
            });
            return;
        }
        close();
    }

    /**
     * Registers a listener notified when closing begins so UI views and auxiliary resources can detach.
     *
     * <p>Explicit {@link #close()} and unexpected host termination share a single notification cycle.
     * Listeners registered after closing has already started are notified asynchronously; concurrent
     * registration and closing neither drop nor duplicate notifications. Calling {@code close()} on
     * the returned handle is idempotent and unregisters the listener if it has not yet fired.
     *
     * <p>Listeners execute asynchronously outside the browser event thread without delaying shutdown;
     * UI listeners should enqueue cleanup onto their toolkit thread without blocking. Firing does not
     * imply that the host process has already exited.
     *
     * @param listener callback invoked when closing begins (must not be {@code null})
     * @return registration handle for unsubscribing
     */
    public AutoCloseable onClosing(Runnable listener) {
        return closingListeners.register(listener);
    }

    /**
     * Closes this browser instance: requests graceful shutdown, forcibly terminates the standalone
     * host process if needed, and cleans up the runtime directory (archiving host logs and diagnostic
     * status next to the runtime root on abnormal termination).
     *
     * <p>May block for up to a few seconds while waiting for the host process to exit; avoid calling
     * directly on UI event dispatch threads such as the Swing EDT.
     */
    @Override
    public void close() {
        // A request may fail before the queued disconnect callback executes.
        if (channel.disconnection() != null) retainRuntimeDiagnostic.set(true);
        if (!closing.compareAndSet(false, true)) {
            return;
        }
        if (retainRuntimeDiagnostic.get()) writeRuntimeDiagnostic("BEFORE_CLOSE");
        closingListeners.begin();
        eventSubscriptions.close();
        closeAsyncCallbacks();
        promiseHandlers.clear();
        promiseFrames.clear();
        liveJsHandles.clear();
        jsHandleFrames.clear();
        javaObjects.clear();
        javaObjectIds.clear();
        if (options.profile() != null) {
            options.profile().detach(this);
        }
        try {
            // Request graceful shutdown first so the host closes the browser and exits its message loop cleanly.
            channel.request(MessageType.SHUTDOWN, new byte[0]).get(1, TimeUnit.SECONDS);
        } catch (Exception ignored) {
            // Host already exited or timed out; fall through to forcible termination below.
        }
        channel.close();
        if (owningEngine != null) {
            closeInEngine();
            return;
        }
        try {
            if (!process.waitFor(2, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                process.waitFor(2, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
        }
        frames.close();
        FrameBuffer popupFrames = popup.frames();
        if (popupFrames != null) {
            popupFrames.close();
        }
        if (ownedExecutor != null) {
            ownedExecutor.shutdownNow();
        }
        ExecutorService domPool = domExecutor;
        if (domPool != null) {
            domPool.shutdownNow();
        }
        if (retainRuntimeDiagnostic.get()) {
            writeRuntimeDiagnostic("AFTER_CLOSE_WAIT");
            // Archive only this instance's original log and status outside the
            // runtime root before removing a stopped instance. Profile data and
            // message bodies never enter this archive.
            if (!process.isAlive()) {
                if (archiveRuntimeDiagnostic()) deleteRecursively(instanceDirectory);
                else cleanRuntimeKeepingDiagnostic();
            }
        } else if (!process.isAlive()) {
            deleteRecursively(instanceDirectory);
        }
        if (ownedSocketDirectory != null && !process.isAlive()) {
            deleteRecursively(ownedSocketDirectory);
        }
        if (!frameDirectory.equals(instanceDirectory) && !process.isAlive()) {
            deleteRecursively(frameDirectory);
        }
        fireBrowserClosed();
    }

    /** Closes an engine-owned browser without waiting on or terminating the shared engine host process. */
    private void closeInEngine() {
        frames.close();
        FrameBuffer popupFrames = popup.frames();
        if (popupFrames != null) {
            popupFrames.close();
        }
        if (ownedExecutor != null) {
            ownedExecutor.shutdownNow();
        }
        ExecutorService domPool = domExecutor;
        if (domPool != null) {
            domPool.shutdownNow();
        }
        deleteRecursively(instanceDirectory);
        if (ownedSocketDirectory != null) {
            deleteRecursively(ownedSocketDirectory);
        }
        if (!frameDirectory.equals(instanceDirectory)) {
            deleteRecursively(frameDirectory);
        }
        fireBrowserClosed();
    }

    /**
     * Enables or disables HTML5 drag-and-drop initiated inside the page (cancelled immediately when disabled).
     * <b>Internal use</b> by UI component {@code DragAndDrop.enable()} / {@code disable()}; enabled by default.
     */
    public CompletableFuture<Void> setDragAndDropEnabled(boolean enabled) {
        return send(MessageType.DRAG_CONFIG, new BodyWriter().u8(enabled ? 1 : 0).toBytes());
    }

    /**
     * Display descriptor reflecting the scale factor currently used to render frames (updates after
     * {@link #resize(int, int, double)} when moving across monitors). Corresponds to JxBrowser's {@code Browser.display()}.
     */
    public io.vlinx.webview.os.Display display() {
        float scale = (float) frameBuffer().scaleFactor();
        return () -> scale;
    }

    /**
     * Profile associated with this browser: the owning profile for engine browsers (default profile if unspecified),
     * or {@code BrowserOptions.profile()} for standalone {@link #launch} browsers ({@code null} if unset).
     * Corresponds to JxBrowser's {@code Browser.profile()}.
     */
    public io.vlinx.webview.profile.Profile profile() {
        return options.profile();
    }

    /**
     * Owning {@link Engine}, or {@code null} for standalone instances launched directly via {@link #launch}.
     */
    public Engine engine() {
        return owningEngine;
    }

    /** Fires JxBrowser-style {@code BrowserClosed} at most once (shared between explicit close and host termination) and closes typed subscriptions. */
    private void fireBrowserClosed() {
        Path claimed = claimedUserDataDir;
        if (claimed != null) USER_DATA_DIRS_IN_USE.remove(claimed);
        if (!browserClosedFired.compareAndSet(false, true)) return;
        if (owningEngine != null) {
            owningEngine.browserClosed(this);
            options.profile().detach(this);
        }
        typedEventSubscriptions.dispatch(new TypedBrowserClosed(this));
        typedEventSubscriptions.close();
    }

    private final java.util.concurrent.atomic.AtomicBoolean browserClosedFired = new java.util.concurrent.atomic.AtomicBoolean();

    /** Active user-data directories ({@code EngineOptions.userDataDir}) claimed in this JVM; at most one live instance per directory. */
    private static final java.util.Set<Path> USER_DATA_DIRS_IN_USE = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Claims exclusive in-process ownership of a user-data directory (also used by {@link Engine}); returns {@code false} if already claimed. */
    static boolean claimUserDataDir(Path directory) {
        return USER_DATA_DIRS_IN_USE.add(directory);
    }

    static void releaseUserDataDir(Path directory) {
        USER_DATA_DIRS_IN_USE.remove(directory);
    }
    /** User-data directory claimed by this standalone instance and released on close, or {@code null} if unused. */
    private volatile Path claimedUserDataDir;

    private record TypedBrowserClosed(Browser browser) implements io.vlinx.webview.browser.event.BrowserClosed { }

    /** Rendering mode configured when this browser was created. */
    public RenderingMode renderingMode() {
        if (!isAlive()) throw new ObjectClosedException("Browser is closed");
        return options.renderingMode();
    }

    /**
     * Windowed mode: reparents the browser's native window into the UI component's native container
     * ({@code HWND} on Windows, X11 window ID on Linux) and resizes it to fill. Queued by the host
     * if browser creation is still pending. <b>For UI toolkit components</b>; macOS uses {@link MacSurfaceLayer}.
     *
     * @throws UnsupportedRenderingModeException if the browser does not use {@link RenderingMode#HARDWARE_ACCELERATED}
     */
    public CompletableFuture<Void> attachWindow(long parentHandle) {
        requireWindowed();
        return send(MessageType.WINDOW_ATTACH, new BodyWriter().i64(parentHandle).toBytes());
    }

    /** macOS windowed mode: instructs the host to deliver Mach/IOSurface frames to {@code surfaceService} (see {@link MacSurfaceLayer}). */
    CompletableFuture<Void> attachSurface(long view, String surfaceService) {
        requireWindowed();
        return send(MessageType.WINDOW_ATTACH, new BodyWriter().i64(view).string(surfaceService).toBytes());
    }

    /**
     * Windowed mode: parks and hides the browser's native window inside the host before the embedding
     * UI container is destroyed or reparented, preventing native window destruction. <b>For UI toolkit components.</b>
     *
     * @throws UnsupportedRenderingModeException if the browser does not use {@link RenderingMode#HARDWARE_ACCELERATED}
     */
    public CompletableFuture<Void> detachWindow() {
        requireWindowed();
        return send(MessageType.WINDOW_DETACH, new byte[0]);
    }

    private void requireWindowed() {
        if (options.renderingMode() != RenderingMode.HARDWARE_ACCELERATED) {
            throw new UnsupportedRenderingModeException(options.renderingMode());
        }
    }

    private synchronized void writeRuntimeDiagnostic(String phase) {
        ControlChannel.Disconnection failure = channel == null ? null : channel.disconnection();
        boolean alive = process.isAlive();
        String exit = alive ? "UNKNOWN" : Integer.toString(process.exitValue());
        if (firstDiagnosticPhase == null) {
            firstDiagnosticPhase = phase;
            firstObservedHostAlive = alive;
            firstObservedHostExit = exit;
        }
        String text = "phase=" + phase + "\ninstanceDirectory=" + instanceDirectory
                + "\nhostLog=" + instanceDirectory.resolve("host.log")
                + "\nhostLogPresent=" + Files.isRegularFile(instanceDirectory.resolve("host.log"))
                + "\nhostPid=" + process.pid() + "\nhostAlive=" + alive
                + "\nhostExitCode=" + exit + "\nterminationSignal=" + runtimeTerminationSignal
                + "\nfirstObservationPhase=" + firstDiagnosticPhase
                + "\nfirstObservedHostAlive=" + firstObservedHostAlive
                + "\nfirstObservedHostExitCode=" + firstObservedHostExit
                + "\ncontrolOperation=" + (failure == null ? "UNKNOWN" : failure.operation())
                + "\ncontrolKind=" + (failure == null ? "UNKNOWN" : failure.kind())
                + "\ncontrolErrorClass=" + (failure == null ? "UNKNOWN" : failure.errorClass()) + "\n";
        try {
            Files.writeString(instanceDirectory.resolve("runtime-diagnostic.txt"), text, StandardCharsets.UTF_8);
        } catch (IOException unavailable) {
            // Keep the original host.log even if the status file cannot be written.
        }
    }

    private void cleanRuntimeKeepingDiagnostic() {
        try (var children = Files.list(instanceDirectory)) {
            children.filter(path -> !path.getFileName().toString().equals("host.log")
                    && !path.getFileName().toString().equals("runtime-diagnostic.txt"))
                    .forEach(Browser::deleteRecursively);
        } catch (IOException unavailable) {
            // Preserve unavailable diagnostics rather than deleting their parent.
        }
    }

    private synchronized boolean archiveRuntimeDiagnostic() {
        Path runtimeRoot = options.runtimeDirectory().toAbsolutePath().normalize();
        if (runtimeRoot.getFileName() == null) return false;
        Path archiveRoot = runtimeRoot.resolveSibling(runtimeRoot.getFileName() + "-diagnostics");
        try {
            if (Files.isSymbolicLink(archiveRoot)) throw new IOException("Diagnostic archive root must not be a symbolic link");
            try {
                Files.createDirectories(archiveRoot, java.nio.file.attribute.PosixFilePermissions
                        .asFileAttribute(java.nio.file.attribute.PosixFilePermissions.fromString("rwx------")));
            } catch (UnsupportedOperationException nonPosix) {
                Files.createDirectories(archiveRoot);
            }
            Path archive;
            try {
                archive = Files.createTempDirectory(archiveRoot, "host-" + process.pid() + "-",
                        java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
                                java.nio.file.attribute.PosixFilePermissions.fromString("rwx------")));
            } catch (UnsupportedOperationException nonPosix) {
                archive = Files.createTempDirectory(archiveRoot, "host-" + process.pid() + "-");
            }
            Path status = instanceDirectory.resolve("runtime-diagnostic.txt");
            if (!Files.isRegularFile(status, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Runtime diagnostic status file was not saved");
            }
            for (String name : List.of("host.log", "runtime-diagnostic.txt")) {
                Path original = instanceDirectory.resolve(name);
                if (!Files.isRegularFile(original, java.nio.file.LinkOption.NOFOLLOW_LINKS)) continue;
                Path saved = archive.resolve(name);
                Files.copy(original, saved);
                try {
                    Files.setPosixFilePermissions(saved,
                            java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
                } catch (UnsupportedOperationException nonPosix) {
                    // Windows preserves the containing directory's access policy.
                }
            }
            Files.writeString(archive.resolve("runtime-diagnostic.txt"),
                    "diagnosticArchive=" + archive + "\nhostLogArchive=" + archive.resolve("host.log") + "\n",
                    StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.APPEND);
            System.err.println("[vlx-webview] Host runtime diagnostics saved in " + archive);
            return true;
        } catch (IOException unavailable) {
            // Keep the originals if archival is incomplete; never erase the sole
            // evidence to make the runtime directory appear clean.
            System.err.println("[vlx-webview] Runtime diagnostic archival incomplete; keeping instance directory: " + instanceDirectory);
            return false;
        }
    }

    /**
     * Resolves the directory where shared-memory frame files are placed. On macOS and Linux this is
     * simply {@code instanceDirectory}.
     *
     * <p>On Windows, memory-mapped files cannot be unlinked while mapped, and Java's {@code MappedByteBuffer}
     * releases its mapping asynchronously upon garbage collection (UI views may still be painting from it;
     * see {@link FrameBuffer#close()}). Storing frame files under {@code <runtimeRoot>/frames/<id>} allows
     * {@code instanceDirectory} (cache, logs, socket) to be deleted immediately on close while stale frame
     * directories are cleaned up by {@link LeftoverCleaner} or swept on first browser launch in the next JVM run.
     */
    static Path frameDirectory(Path runtimeRoot, Path instanceDirectory) throws IOException {
        if (!System.getProperty("os.name", "").startsWith("Windows")) return instanceDirectory;
        Path frames = runtimeRoot.resolve("frames");
        if (FRAMES_SWEPT.compareAndSet(false, true) && Files.isDirectory(frames)) {
            try (var stale = Files.list(frames)) {
                stale.forEach(Browser::deleteOnce);
            } catch (IOException | UncheckedIOException ignored) {
                // Best-effort sweep; locked files in use by other instances are skipped.
            }
        }
        Path directory = frames.resolve(instanceDirectory.getFileName().toString());
        Files.createDirectories(directory);
        return directory;
    }

    private static final AtomicBoolean FRAMES_SWEPT = new AtomicBoolean();

    static void deleteRecursively(Path directory) {
        if (!deleteOnce(directory)) LeftoverCleaner.add(directory);
    }

    /** Performs a single deletion pass, skipping locked entries, and returns {@code true} if {@code directory} no longer exists. */
    private static boolean deleteOnce(Path directory) {
        if (!Files.exists(directory)) return true;
        try (var paths = Files.walk(directory)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // Deferred to LeftoverCleaner.
                }
            });
        } catch (IOException | UncheckedIOException e) {
            // Concurrent file disappearance or access error during traversal; deferred to LeftoverCleaner.
        }
        return !Files.exists(directory);
    }

    /**
     * Asynchronously retries deleting runtime directories that could not be removed in one pass on
     * {@link #close()}, polling for up to one minute without blocking the caller.
     *
     * <p>Primarily needed on Windows where open file handles (slowly exiting host child processes or
     * GC-pending {@link FrameBuffer} memory mappings) block immediate deletion; periodically nudges GC
     * on Windows so stale mappings release sooner.
     */
    static final class LeftoverCleaner {
        private static final java.util.Set<Path> PENDING = java.util.concurrent.ConcurrentHashMap.newKeySet();
        private static final boolean WINDOWS = System.getProperty("os.name", "").startsWith("Windows");
        private static Thread thread;

        static synchronized void add(Path directory) {
            PENDING.add(directory);
            if (thread != null && thread.isAlive()) return;
            thread = new Thread(LeftoverCleaner::run, "vlx-runtime-cleaner");
            thread.setDaemon(true);
            thread.start();
        }

        private static void run() {
            long deadline = System.currentTimeMillis() + 60_000;
            long nextGc = 0;
            while (!PENDING.isEmpty() && System.currentTimeMillis() < deadline) {
                try {
                    Thread.sleep(500);
                } catch (InterruptedException e) {
                    return;
                }
                if (WINDOWS && System.currentTimeMillis() >= nextGc) {
                    System.gc();
                    nextGc = System.currentTimeMillis() + 5_000;
                }
                PENDING.removeIf(Browser::deleteOnce);
            }
            synchronized (LeftoverCleaner.class) {
                thread = null;
                if (!PENDING.isEmpty() && System.currentTimeMillis() >= deadline) {
                    System.err.println("[vlx-webview] Runtime directories not fully cleaned within 1 minute; deferred to next startup: " + PENDING);
                    PENDING.clear();
                }
            }
        }
    }
}
