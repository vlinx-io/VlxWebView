package io.vlinx.webview;

import io.vlinx.webview.scheme.SchemeHandler;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/**
 * Configuration parameters for launching a browser instance. Construct via {@link #builder()};
 * all options except the host executable (when not discoverable via classpath binaries or system
 * properties) provide sensible defaults.
 *
 * <p>The instance ID, shared-memory file path, control socket path, and cache directory must be
 * unique per instance. By default they are derived automatically from the generated instance ID.
 */
public final class BrowserOptions {

    private final Path hostExecutable;
    private final String instanceId;
    private final Path runtimeDirectory;
    private final String url;
    private final int width;
    private final int height;
    private final double deviceScaleFactor;
    private final Duration startupTimeout;
    private final Duration domTimeout;
    private final Executor callbackExecutor;
    private final boolean inheritHostOutput;
    private final boolean traceInput;
    private final String jsObjectName;
    private final int devToolsPort;
    private final List<String> customSchemes;
    private final Map<String, SchemeHandler> schemeHandlers;
    private final PopupPolicy popupPolicy;
    private final boolean sharedTexture;
    /** {@code null} means inherit from {@link EngineOptions}. */
    private final RenderingMode renderingMode;
    private final int frameRate;
    private final BrowserSettings settings;
    private final EngineOptions engine;
    private final io.vlinx.webview.profile.Profile profile;
    private final List<Consumer<BrowserEvent>> listeners;

    /**
     * Validates that {@code renderingMode} is non-null. Both rendering modes are supported on
     * Windows, Linux (X11), and macOS, subject to UI toolkit widget availability (currently only
     * the SWT widget supports windowed mode). <b>Internal use only.</b>
     *
     * @throws NullPointerException if {@code renderingMode} is {@code null}
     */
    static RenderingMode checkSupported(RenderingMode renderingMode) {
        return java.util.Objects.requireNonNull(renderingMode, "renderingMode");
    }

    /** Effective rendering mode for this browser: returns the explicit override if set, or inherits from {@link EngineOptions}. */
    public RenderingMode renderingMode() {
        if (renderingMode != null) return renderingMode;
        return engine == null ? RenderingMode.OFF_SCREEN : engine.renderingMode();
    }

    private BrowserOptions(Builder builder) {
        Path chromiumDir = builder.engine == null ? null : builder.engine.chromiumDir();
        Path host = builder.hostExecutableSet ? builder.hostExecutable
                : chromiumDir != null ? EngineOptions.hostIn(chromiumDir) : builder.hostExecutable;
        if (host == null) host = ChromiumBinaries.resolveHost(null);
        this.hostExecutable = Objects.requireNonNull(host,
                "Host executable not specified: call hostExecutable(...), set EngineOptions.chromiumDir, "
                        + "define system property vlxwebview.host, or add the platform binary JAR to dependencies");
        this.instanceId = builder.instanceId != null ? builder.instanceId : generateInstanceId();
        this.runtimeDirectory = builder.runtimeDirectory != null
                ? builder.runtimeDirectory
                : defaultRuntimeDirectory();
        this.url = builder.url;
        this.width = builder.width;
        this.height = builder.height;
        this.deviceScaleFactor = builder.deviceScaleFactor;
        this.startupTimeout = builder.startupTimeout;
        this.domTimeout = builder.domTimeout;
        this.callbackExecutor = builder.callbackExecutor;
        this.inheritHostOutput = builder.inheritHostOutput;
        this.traceInput = builder.traceInput;
        this.jsObjectName = builder.jsObjectName;
        this.devToolsPort = builder.devToolsPort;
        this.customSchemes = List.copyOf(builder.customSchemes);
        this.schemeHandlers = Map.copyOf(builder.schemeHandlers);
        this.popupPolicy = builder.popupPolicy;
        this.sharedTexture = builder.sharedTexture;
        this.renderingMode = builder.renderingMode;
        this.frameRate = builder.frameRate;
        this.settings = builder.settings;
        this.engine = builder.engine;
        this.profile = builder.profile;
        this.listeners = List.copyOf(builder.listeners);
        for (String scheme : customSchemes) {
            if (!scheme.matches("[a-z0-9-]+")) {
                throw new IllegalArgumentException(
                        "Custom scheme name may only contain lowercase letters, digits, and hyphens: " + scheme);
            }
        }
        for (String scheme : schemeHandlers.keySet()) {
            if (!customSchemes.contains(scheme)) {
                throw new IllegalArgumentException("Registered a scheme handler for '" + scheme
                        + "' without declaring customScheme(\"" + scheme + "\"). "
                        + "Custom schemes must be declared before startup due to CEF constraints");
            }
        }
        if (jsObjectName == null || jsObjectName.isBlank()) {
            throw new IllegalArgumentException("Injected JavaScript global object name must not be blank");
        }
        if (devToolsPort > 0 && devToolsPort < 10000) {
            throw new IllegalArgumentException(
                    "Remote debugging port must be >= 10000 (got " + devToolsPort
                            + "); low port numbers frequently conflict with other services");
        }
        if (devToolsPort > 65535) {
            throw new IllegalArgumentException("Remote debugging port out of range: " + devToolsPort);
        }
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("Viewport dimensions must be positive, got " + width + "x" + height);
        }
        if (deviceScaleFactor < 0.5 || deviceScaleFactor > 8.0) {
            throw new IllegalArgumentException("Device scale factor must be between 0.5 and 8.0, got " + deviceScaleFactor);
        }
    }

    /** Clones these options while replacing host, engine options, and profile with those owned by an {@link Engine} (see {@link Engine#newBrowser(BrowserOptions)}). */
    BrowserOptions inEngine(Path engineHost, EngineOptions engineOptions, io.vlinx.webview.profile.Profile engineProfile) {
        return new BrowserOptions(this, engineHost, engineOptions, engineProfile);
    }

    private BrowserOptions(BrowserOptions from, Path engineHost, EngineOptions engineOptions,
                           io.vlinx.webview.profile.Profile engineProfile) {
        this.instanceId = from.instanceId;
        this.runtimeDirectory = from.runtimeDirectory;
        this.url = from.url;
        this.width = from.width;
        this.height = from.height;
        this.deviceScaleFactor = from.deviceScaleFactor;
        this.startupTimeout = from.startupTimeout;
        this.domTimeout = from.domTimeout;
        this.callbackExecutor = from.callbackExecutor;
        this.inheritHostOutput = from.inheritHostOutput;
        this.traceInput = from.traceInput;
        this.jsObjectName = from.jsObjectName;
        this.devToolsPort = from.devToolsPort;
        this.customSchemes = from.customSchemes;
        this.schemeHandlers = from.schemeHandlers;
        this.popupPolicy = from.popupPolicy;
        this.sharedTexture = from.sharedTexture;
        this.renderingMode = from.renderingMode;
        this.frameRate = from.frameRate;
        this.settings = from.settings;
        this.listeners = from.listeners;
        this.hostExecutable = engineHost;
        this.engine = engineOptions;
        this.profile = engineProfile;
    }

    public static Builder builder() {
        return new Builder();
    }

    /**
     * Generates an instance ID consisting of a leading epoch-millisecond timestamp followed by a random suffix.
     * Leading timestamps keep runtime directories sorted in launch order for easier diagnostics, while the random
     * suffix prevents collisions between instances started within the same millisecond.
     */
    static String generateInstanceId() {
        String random = UUID.randomUUID().toString().substring(0, 8);
        return String.format(Locale.ROOT, "%d-%s", System.currentTimeMillis(), random);
    }

    /**
     * Default parent directory for ephemeral runtime files (shared memory, control sockets, and temporary CEF cache).
     *
     * <p>Keep this path relatively short because Unix domain socket paths have a strict length limit (~100 bytes).
     *
     * <p>Override via system property {@code vlxwebview.runtimeDir} or environment variable {@code VLXWEBVIEW_RUNTIME_DIR},
     * which packaged applications can use to place runtime directories inside their own cache folder.
     */
    static Path defaultRuntimeDirectory() {
        String fromProperty = System.getProperty("vlxwebview.runtimeDir");
        if (fromProperty != null && !fromProperty.isBlank()) {
            return Path.of(fromProperty);
        }
        String fromEnv = System.getenv("VLXWEBVIEW_RUNTIME_DIR");
        if (fromEnv != null && !fromEnv.isBlank()) {
            return Path.of(fromEnv);
        }
        return Path.of(System.getProperty("user.home"), "Temp", "vlx-webview");
    }

    /** Resolves the host executable path from system property {@code vlxwebview.host} or environment variable {@code VLXWEBVIEW_HOST}, or {@code null} if neither is set. */
    public static Path defaultHostExecutable() {
        String fromProperty = System.getProperty("vlxwebview.host");
        if (fromProperty != null && !fromProperty.isBlank()) {
            return Path.of(fromProperty);
        }
        String fromEnv = System.getenv("VLXWEBVIEW_HOST");
        if (fromEnv != null && !fromEnv.isBlank()) {
            return Path.of(fromEnv);
        }
        return null;
    }

    /**
     * Path to the native host executable. Precedence: explicit {@link Builder#hostExecutable} value,
     * then {@code EngineOptions.chromiumDir} ({@code vlxhost.app/Contents/MacOS/vlxhost} on macOS,
     * {@code vlxhost.exe} on Windows, {@code vlxhost} on Linux), then system property {@code vlxwebview.host}
     * or environment variable {@code VLXWEBVIEW_HOST}, and finally extracted classpath binaries.
     */
    public Path hostExecutable() {
        return hostExecutable;
    }

    public String instanceId() {
        return instanceId;
    }

    public Path runtimeDirectory() {
        return runtimeDirectory;
    }

    /** User profile to use; when {@code null}, a temporary per-instance profile directory is created and discarded on close. */
    public io.vlinx.webview.profile.Profile profile() {
        return profile;
    }

    public String url() {
        return url;
    }

    /** Viewport width in device-independent pixels (DIP). Physical pixel width equals DIP width multiplied by {@link #deviceScaleFactor()}. */
    public int width() {
        return width;
    }

    /** Viewport height in device-independent pixels (DIP). */
    public int height() {
        return height;
    }

    /** Initial device scale factor used at startup; UI components renegotiate the actual display scale once shown on screen. */
    public double deviceScaleFactor() {
        return deviceScaleFactor;
    }

    /**
     * Maximum time to wait for a synchronous DOM call before failing. Defaults to 30 seconds.
     *
     * <p>Normal DOM calls complete within milliseconds; hitting this timeout typically means the
     * render process is blocked on a long-running JavaScript loop. Enforcing an upper bound fails
     * fast with an actionable timeout rather than hanging the calling thread indefinitely.
     */
    public Duration domTimeout() {
        return domTimeout;
    }

    public Duration startupTimeout() {
        return startupTimeout;
    }

    public Executor callbackExecutor() {
        return callbackExecutor;
    }

    public boolean inheritHostOutput() {
        return inheritHostOutput;
    }

    /** Whether the host logs every received mouse event for input-drop diagnostics. */
    public boolean traceInput() {
        return traceInput;
    }

    /** Name of the injected JavaScript global bridge object ({@code window.<jsObjectName>}). */
    public String jsObjectName() {
        return jsObjectName;
    }

    /** Remote debugging port: {@code < 0} disables remote debugging, {@code 0} picks an ephemeral free port, {@code > 0} binds the specified port. */
    public int devToolsPort() {
        return devToolsPort;
    }

    /** Custom URL scheme names declared for this instance. */
    public List<String> customSchemes() {
        return customSchemes;
    }

    /** Custom scheme handlers bound at startup. Handlers can also be bound or replaced later via {@link Browser#bindScheme}. */
    public Map<String, SchemeHandler> schemeHandlers() {
        return schemeHandlers;
    }

    /**
     * Whether to enable the GPU shared-texture frame delivery path (<b>disabled by default</b>).
     *
     * <p>When enabled, the host stops writing pixel buffers into shared memory and instead copies
     * CEF's GPU surface (e.g., {@code IOSurface} on macOS) into a host-managed ring of shared surfaces,
     * publishing their global IDs in {@code frame.gpu}. Displaying shared textures requires a UI
     * component capable of importing native GPU surfaces (currently supported only by the dedicated
     * SWT GPU surface path on JDK 22+; see {@code docs/gpu-shared-texture-and-ui-toolkits.md}).
     *
     * <p><b>Standard shared-memory UI components will render a blank view when this option is enabled</b>
     * because Swing, JavaFX, SWT, and Compose components read pixel frames from shared memory.
     */
    public boolean sharedTexture() {
        return sharedTexture;
    }

    /**
     * Target frame rate for off-screen rendering, or {@code 0} to use the engine default (30 FPS).
     *
     * <p>Actual frame delivery rate also depends on how quickly the page content itself produces frames.
     */
    public int frameRate() {
        return frameRate;
    }

    /**
     * Launch-time browser settings. Defaults to {@link BrowserSettings#defaults()}, leaving every
     * setting at the engine's built-in default.
     */
    public BrowserSettings settings() {
        return settings;
    }

    /**
     * Engine-level startup options. Defaults to {@link EngineOptions#defaults()}.
     */
    public EngineOptions engine() {
        return engine;
    }

    /** Policy controlling how new-window requests from the page are handled. */
    public PopupPolicy popupPolicy() {
        return popupPolicy;
    }

    public List<Consumer<BrowserEvent>> listeners() {
        return listeners;
    }

    public static final class Builder {

        private Path hostExecutable = defaultHostExecutable();
        /** {@code true} when {@code hostExecutable(nonNull)} was called explicitly, taking precedence over {@code EngineOptions.chromiumDir}. */
        private boolean hostExecutableSet;
        private String instanceId;
        private Path runtimeDirectory;
        private String url = "about:blank";
        private int width = 1280;
        private int height = 800;
        private double deviceScaleFactor = 1.0;
        private Duration startupTimeout = Duration.ofSeconds(20);
        private Duration domTimeout = Duration.ofSeconds(30);
        private Executor callbackExecutor;
        private boolean inheritHostOutput;
        private boolean traceInput;
        private String jsObjectName = "vlx";
        private int devToolsPort = -1;
        private final List<String> customSchemes = new ArrayList<>();
        private final Map<String, SchemeHandler> schemeHandlers = new LinkedHashMap<>();
        private PopupPolicy popupPolicy = PopupPolicy.NAVIGATE_IN_PLACE;
        private boolean sharedTexture;
        private RenderingMode renderingMode;
        private int frameRate;
        private BrowserSettings settings = BrowserSettings.defaults();
        private EngineOptions engine = EngineOptions.defaults();
        private io.vlinx.webview.profile.Profile profile;

        /**
         * Attaches a user profile (storing cookies, cache, and saved credentials in its directory);
         * see {@link io.vlinx.webview.profile.Profiles}. A persistent profile directory can only be
         * used by one standalone process at a time; incognito profiles have no such restriction.
         */
        public Builder profile(io.vlinx.webview.profile.Profile value) {
            this.profile = value;
            return this;
        }
        private final List<Consumer<BrowserEvent>> listeners = new ArrayList<>();

        /** Path to the native host executable ({@code vlxhost.app/Contents/MacOS/vlxhost} on macOS, {@code vlxhost.exe} on Windows, {@code vlxhost} on Linux). */
        public Builder hostExecutable(Path value) {
            this.hostExecutable = value;
            this.hostExecutableSet = value != null;
            return this;
        }

        /** Sets an explicit instance ID. Leave unset to generate a unique ID automatically. */
        public Builder instanceId(String value) {
            this.instanceId = value;
            return this;
        }

        /** Parent directory for runtime files; each instance creates a subdirectory named after its instance ID. */
        public Builder runtimeDirectory(Path value) {
            this.runtimeDirectory = value;
            return this;
        }

        /** Initial URL to load upon launch. */
        public Builder url(String value) {
            this.url = value;
            return this;
        }

        /** Initial viewport dimensions in device-independent pixels (DIP). */
        public Builder size(int width, int height) {
            this.width = width;
            this.height = height;
            return this;
        }

        /**
         * Initial device scale factor ({@code 1.0} for standard displays, {@code 2.0} for HiDPI/Retina).
         *
         * <p>Usually unnecessary when using a UI component such as {@code BrowserPanel}, which detects
         * the monitor's actual scale factor when displayed and updates automatically across monitors.
         * Set this manually mainly for headless frame capture without a UI toolkit component.
         */
        public Builder deviceScaleFactor(double value) {
            this.deviceScaleFactor = value;
            return this;
        }

        /** Maximum duration to wait for a synchronous DOM call (defaults to 30 seconds). */
        public Builder domTimeout(Duration value) {
            if (value == null || value.isNegative() || value.isZero()) {
                throw new IllegalArgumentException("DOM call timeout must be positive");
            }
            this.domTimeout = value;
            return this;
        }

        /** Maximum duration to wait for the native host to launch and connect to the control channel. */
        public Builder startupTimeout(Duration value) {
            this.startupTimeout = value;
            return this;
        }

        /**
         * Executor on which browser events and request completions are dispatched. When omitted, a dedicated
         * single-threaded daemon executor is created for this instance and shut down on close.
         *
         * <p>Because this thread also completes response futures, avoid blocking or long-running work inside callbacks.
         */
        public Builder callbackExecutor(Executor value) {
            this.callbackExecutor = value;
            return this;
        }

        /**
         * Whether to inherit the current process's stdout/stderr for the native host. Defaults to {@code false},
         * redirecting output to {@code host.log} inside the instance directory so logs from concurrent instances
         * stay separate.
         */
        public Builder inheritHostOutput(boolean value) {
            this.inheritHostOutput = value;
            return this;
        }

        /**
         * Instructs the host to log every mouse event both when received on the socket thread and when forwarded
         * to CEF on the UI thread. Enable only when diagnosing dropped input, as mouse movement produces heavy output.
         */
        public Builder traceInput(boolean value) {
            this.traceInput = value;
            return this;
        }

        /**
         * Name of the JavaScript global object exposed to pages for calling Java (defaults to {@code "vlx"},
         * accessed as {@code window.vlx.someFunction(...)}). Customize if {@code window.vlx} collides with page scripts.
         */
        public Builder jsObjectName(String value) {
            this.jsObjectName = value;
            return this;
        }

        /**
         * Opens a Chrome DevTools remote debugging port accessible via {@code http://127.0.0.1:<port>}.
         * Retrieve the active endpoint via {@link Browser#devToolsInfo()}.
         *
         * <p>Disabled by default. Pass {@code 0} to let the Java side pick an available ephemeral port,
         * avoiding port collisions when running multiple instances concurrently.
         *
         * <p>Explicit ports must be {@code >= 10000} to avoid conflicts with common low-numbered service ports.
         */
        public Builder devToolsPort(int value) {
            this.devToolsPort = value;
            return this;
        }

        /** Enables or disables remote debugging using an automatically selected free port (equivalent to {@code devToolsPort(0)}). */
        public Builder devTools(boolean enabled) {
            this.devToolsPort = enabled ? 0 : -1;
            return this;
        }

        /**
         * Declares a custom URL scheme (for example, {@code "app"} so pages can load {@code app://...} URLs).
         *
         * <p><b>Custom schemes must be declared before startup and cannot be added dynamically at runtime.</b>
         * CEF requires custom schemes to be registered consistently in both the browser and render processes
         * during engine initialization. Supply responses via {@link #schemeHandler}.
         *
         * <p>Scheme names may contain only lowercase letters, digits, and hyphens, and must not collide with
         * built-in schemes such as {@code http}, {@code https}, or {@code file}.
         */
        public Builder customScheme(String scheme) {
            this.customSchemes.add(scheme);
            return this;
        }

        /**
         * Declares a custom URL scheme and binds its initial {@link SchemeHandler} before the first navigation
         * starts (equivalent to {@link #customScheme} plus {@link Browser#bindScheme}, installed prior to initial load).
         */
        public Builder schemeHandler(String scheme, SchemeHandler handler) {
            if (!customSchemes.contains(scheme)) {
                customSchemes.add(scheme);
            }
            this.schemeHandlers.put(scheme, handler);
            return this;
        }

        /**
         * Configures how new-window requests from pages are handled (defaults to {@link PopupPolicy#NAVIGATE_IN_PLACE}).
         */
        public Builder popupPolicy(PopupPolicy value) {
            this.popupPolicy = value;
            return this;
        }

        /**
         * Enables or disables the GPU shared-texture frame path (disabled by default).
         * See {@link BrowserOptions#sharedTexture()}.
         */
        public Builder sharedTexture(boolean value) {
            this.sharedTexture = value;
            return this;
        }

        /**
         * Rendering mode for this browser. When unset, inherits {@link EngineOptions#renderingMode()}.
         */
        public Builder renderingMode(RenderingMode value) {
            this.renderingMode = checkSupported(value);
            return this;
        }

        /**
         * Target off-screen rendering frame rate (1 to 240 FPS). Leave unset to use the engine default (30 FPS).
         */
        public Builder frameRate(int value) {
            this.frameRate = value;
            return this;
        }

        /**
         * Launch-time browser settings (JavaScript, image loading, background color, fonts, etc.).
         *
         * <p><b>Launch-time settings are passed to CEF during browser creation</b>; see {@link BrowserSettings}
         * for details on which settings can also be mutated live via {@link Browser#settings()}.
         */
        public Builder settings(BrowserSettings value) {
            this.settings = value == null ? BrowserSettings.defaults() : value;
            return this;
        }

        /**
         * Engine-level startup options (user agent, UI language, incognito mode, disk cache limit, extra switches).
         *
         * <p><b>Must be configured prior to startup</b> because these options map to {@code CefSettings}
         * and Chromium command-line switches evaluated during engine initialization.
         */
        public Builder engine(EngineOptions value) {
            this.engine = value == null ? EngineOptions.defaults() : value;
            return this;
        }

        /**
         * Registers an event listener before the browser launches.
         *
         * <p>Early lifecycle events such as {@link BrowserEvent.BrowserCreated} can arrive as soon as the
         * control channel connects, before {@code Browser.launch} returns; attach listeners here to ensure
         * early events are not missed.
         */
        public Builder listener(Consumer<BrowserEvent> value) {
            this.listeners.add(value);
            return this;
        }

        public BrowserOptions build() {
            return new BrowserOptions(this);
        }
    }
}
