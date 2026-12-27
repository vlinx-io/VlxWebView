package io.vlinx.webview;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Engine-level startup options: user agent, UI language, incognito mode, disk cache size limit,
 * sandbox policy, and extra Chromium command-line switches. Used with {@link Engine#newInstance(EngineOptions)}
 * or attached to standalone browsers via {@link BrowserOptions.Builder#engine}.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.engine.EngineOptions}.
 *
 * <pre>{@code
 * Browser browser = Browser.launch(BrowserOptions.builder()
 *         .engine(EngineOptions.builder()
 *                 .userAgent("MyApp/1.0")
 *                 .language("zh-CN")
 *                 .incognito(true)
 *                 .build())
 *         .build());
 * }</pre>
 *
 * <h2>Evaluated at Startup Only</h2>
 *
 * <p>These options map either to {@code CefSettings} evaluated during {@code CefInitialize} or to
 * Chromium process command-line switches. Because both are fixed when the native host process starts,
 * engine options cannot be changed after startup.
 *
 * <h2>Standalone Browser vs. Shared Engine</h2>
 *
 * <p>Pass {@code EngineOptions} to {@link Engine#newInstance(EngineOptions)} to run multiple browsers
 * sharing profiles inside a single host process, or attach it to {@link BrowserOptions} when launching
 * an isolated single-browser host process via {@link Browser#launch(BrowserOptions)}.
 */
public final class EngineOptions {

    private static final EngineOptions DEFAULTS = builder().build();

    private final String userAgent;
    private final String language;
    private final String acceptLanguages;
    private final boolean incognito;
    private final long diskCacheSize;
    private final boolean webSecurityEnabled;
    private final boolean fileAccessFromFilesAllowed;
    private final boolean gpuEnabled;
    private final boolean autoplayAllowed;
    private final List<String> insecureOriginsTreatedAsSecure;
    private final List<String> switches;
    private final String googleApiKey;
    private final String googleDefaultClientId;
    private final String googleDefaultClientSecret;
    private final java.time.Duration rendererHangTimeout;
    private final PasswordStore passwordStore;
    private final boolean mediaRoutingEnabled;
    private final boolean sandboxDisabled;
    private final boolean dnsOverHttpsDisabled;
    private final boolean dnsQuickCheckDisabled;
    private final java.time.ZoneId timeZone;
    private final Language languageValue;
    private final Integer remoteDebuggingPort;
    private final java.nio.file.Path userDataDir;
    private final java.nio.file.Path chromiumDir;
    private final RenderingMode renderingMode;
    private final java.util.Map<io.vlinx.webview.net.Scheme, io.vlinx.webview.net.callback.InterceptUrlRequestCallback> schemes;

    private EngineOptions(Builder builder) {
        this.languageValue = builder.languageValue;
        this.remoteDebuggingPort = builder.remoteDebuggingPort;
        this.userDataDir = builder.userDataDir;
        this.chromiumDir = builder.chromiumDir;
        this.renderingMode = builder.renderingMode;
        this.schemes = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(builder.schemes));
        this.userAgent = builder.userAgent;
        this.language = builder.language;
        this.acceptLanguages = builder.acceptLanguages;
        this.incognito = builder.incognito;
        this.diskCacheSize = builder.diskCacheSize;
        this.webSecurityEnabled = builder.webSecurityEnabled;
        this.fileAccessFromFilesAllowed = builder.fileAccessFromFilesAllowed;
        this.gpuEnabled = builder.gpuEnabled;
        this.autoplayAllowed = builder.autoplayAllowed;
        this.insecureOriginsTreatedAsSecure = List.copyOf(builder.insecureOrigins);
        this.switches = List.copyOf(builder.switches);
        this.googleApiKey = builder.googleApiKey;
        this.googleDefaultClientId = builder.googleDefaultClientId;
        this.googleDefaultClientSecret = builder.googleDefaultClientSecret;
        this.rendererHangTimeout = builder.rendererHangTimeout;
        this.passwordStore = builder.passwordStore;
        this.mediaRoutingEnabled = builder.mediaRoutingEnabled;
        this.sandboxDisabled = builder.sandboxDisabled;
        this.dnsOverHttpsDisabled = builder.dnsOverHttpsDisabled;
        this.dnsQuickCheckDisabled = builder.dnsQuickCheckDisabled;
        this.timeZone = builder.timeZone;
    }

    /** Returns an empty options instance leaving every setting at the engine's default. */
    public static EngineOptions defaults() {
        return DEFAULTS;
    }

    /**
     * JxBrowser-compatible builder factory setting the default {@link RenderingMode} for browsers in this engine.
     *
     * @throws NullPointerException if {@code renderingMode} is {@code null}
     */
    public static Builder newBuilder(RenderingMode renderingMode) {
        Builder builder = builder();
        builder.renderingMode = BrowserOptions.checkSupported(renderingMode);
        return builder;
    }

    /**
     * Persistent user data directory storing cookies, local storage, and cache across restarts.
     *
     * <p><b>Difference from JxBrowser:</b> returns {@code null} when unset (in which case an ephemeral
     * subdirectory inside the runtime directory is used and deleted on close, whereas JxBrowser pre-populates
     * a generated temp path). When {@code BrowserOptions.profile} is also provided, the profile directory takes precedence.
     */
    public java.nio.file.Path userDataDir() {
        return userDataDir;
    }

    /**
     * Directory containing the native host executable and bundled Chromium framework/binaries.
     * Used when {@code BrowserOptions} does not specify an explicit {@code hostExecutable}.
     *
     * <p><b>Difference from JxBrowser:</b> returns {@code null} when unset rather than a default extraction path.
     */
    public java.nio.file.Path chromiumDir() {
        return chromiumDir;
    }

    /** Resolves the platform-specific host executable path inside {@code dir}. <b>Internal use only.</b> */
    static java.nio.file.Path hostIn(java.nio.file.Path dir) {
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        if (os.contains("mac")) return dir.resolve("vlxhost.app").resolve("Contents").resolve("MacOS").resolve("vlxhost");
        return dir.resolve(os.contains("win") ? "vlxhost.exe" : "vlxhost");
    }

    /** Default rendering mode for browsers in this engine ({@link RenderingMode#OFF_SCREEN} unless set via {@link #newBuilder(RenderingMode)}). */
    public RenderingMode renderingMode() {
        return renderingMode;
    }

    public static Builder builder() {
        return new Builder();
    }

    /** Custom {@code User-Agent} string, or empty if using the engine's default user agent. */
    public java.util.Optional<String> userAgent() {
        return userAgent.isEmpty() ? java.util.Optional.empty() : java.util.Optional.of(userAgent);
    }

    /**
     * UI locale controlling built-in Chromium UI strings and {@code navigator.language}.
     * Defaults to {@link Language#ENGLISH_US}; string tags configured via {@link Builder#language(String)}
     * resolve to the closest matching {@link Language}.
     */
    public Language language() {
        if (languageValue != null) return languageValue;
        if (language.isEmpty()) return Language.ENGLISH_US;
        String[] parts = language.split("[-_]", 2);
        return Language.of(parts[0], parts.length > 1 ? parts[1] : "").orElse(Language.ENGLISH_US);
    }

    /** Chrome DevTools remote debugging port, or empty if disabled. */
    public java.util.Optional<Integer> remoteDebuggingPort() {
        return java.util.Optional.ofNullable(remoteDebuggingPort);
    }

    /** Returns whether incognito mode is enabled. Alias for {@link #incognito()}. */
    public boolean isIncognitoEnabled() {
        return incognito;
    }

    /** Returns whether same-origin web security is disabled. */
    public boolean isWebSecurityDisabled() {
        return !webSecurityEnabled;
    }

    /** Returns whether {@code file://} pages may read other local files. Alias for {@link #fileAccessFromFilesAllowed()}. */
    public boolean isFileAccessFromFilesAllowed() {
        return fileAccessFromFilesAllowed;
    }

    /** Returns whether media may autoplay without prior user interaction. Alias for {@link #autoplayAllowed()}. */
    public boolean isAutoplayEnabled() {
        return autoplayAllowed;
    }

    /** Returns whether GPU hardware acceleration is disabled. */
    public boolean isGpuDisabled() {
        return !gpuEnabled;
    }

    /** HTTP origins treated as secure contexts. Alias for {@link #insecureOriginsTreatedAsSecure()}. */
    public List<String> secureOriginWhiteList() {
        return insecureOriginsTreatedAsSecure;
    }

    /** {@code Accept-Language} HTTP request header value (e.g., {@code "zh-CN,zh;q=0.9"}). */
    public String acceptLanguages() {
        return acceptLanguages;
    }

    /** Uses an in-memory incognito context for web session data; runtime sockets, shared memory, and logs may still write to disk. */
    public boolean incognito() {
        return incognito;
    }

    /** Maximum disk cache size in bytes, or empty if using the engine default. */
    public java.util.Optional<Long> diskCacheSize() {
        return diskCacheSize > 0 ? java.util.Optional.of(diskCacheSize) : java.util.Optional.empty();
    }

    /** Returns whether same-origin web security is enabled ({@code true} by default). */
    public boolean webSecurityEnabled() {
        return webSecurityEnabled;
    }

    /** Returns whether {@code file://} pages may read other local files ({@code false} by default). */
    public boolean fileAccessFromFilesAllowed() {
        return fileAccessFromFilesAllowed;
    }

    /** Returns whether GPU hardware acceleration is enabled ({@code true} by default). */
    public boolean gpuEnabled() {
        return gpuEnabled;
    }

    /** Returns whether media autoplay without a user gesture is allowed ({@code false} by default). */
    public boolean autoplayAllowed() {
        return autoplayAllowed;
    }

    /** HTTP origins treated as secure contexts alongside HTTPS. */
    public List<String> insecureOriginsTreatedAsSecure() {
        return insecureOriginsTreatedAsSecure;
    }

    /** Additional Chromium command-line switches supplied by the caller. */
    public List<String> switches() {
        return switches;
    }

    /** Google API key for Google services (such as Geolocation or Safe Browsing), exported as {@code GOOGLE_API_KEY} when spawning the host. */
    public java.util.Optional<String> googleApiKey() {
        return java.util.Optional.ofNullable(googleApiKey);
    }

    public java.util.Optional<String> googleDefaultClientId() {
        return java.util.Optional.ofNullable(googleDefaultClientId);
    }

    public java.util.Optional<String> googleDefaultClientSecret() {
        return java.util.Optional.ofNullable(googleDefaultClientSecret);
    }

    /**
     * Action threshold after a render process becomes unresponsive. Chromium detects unresponsiveness
     * after a fixed 15-second window; a positive duration terminates the hung render process after this
     * timeout (emitting {@code RenderProcessChanged}), whereas zero waits indefinitely for recovery.
     */
    public java.time.Duration rendererHangTimeout() {
        return rendererHangTimeout;
    }

    /** Linux keyring backend used to store credentials; see {@link PasswordStore}. */
    public java.util.Optional<PasswordStore> passwordStore() {
        return java.util.Optional.ofNullable(passwordStore);
    }

    /** Returns whether media routing (Cast sink discovery and Presentation API) is enabled ({@code false} by default). */
    public boolean isMediaRoutingEnabled() {
        return mediaRoutingEnabled;
    }

    /**
     * Returns whether the Chromium sandbox is disabled. Corresponds to JxBrowser's
     * {@code EngineOptions.isSandboxDisabled()}. Defaults to {@code false} (sandbox enabled).
     *
     * <p>Enabled by default on macOS, Windows x64, and Linux x64. If the host build or runtime
     * environment cannot initialize the sandbox, startup fails explicitly rather than silently downgrading.
     */
    public boolean isSandboxDisabled() {
        return sandboxDisabled;
    }

    /** Returns whether DNS over HTTPS is disabled (sets Chromium preference {@code dns_over_https.mode} to {@code off}). */
    public boolean isDnsOverHttpsDisabled() {
        return dnsOverHttpsDisabled;
    }

    /** Returns whether the WPAD DNS quick check before proxy auto-discovery is disabled (Chromium preference {@code proxy.quick_check_enabled}). */
    public boolean isDnsQuickCheckDisabled() {
        return dnsQuickCheckDisabled;
    }

    /**
     * Time zone override exposed to web pages, or empty to follow the OS time zone.
     * Passed via the {@code TZ} environment variable on macOS and Linux, and applied via DevTools
     * emulation on Windows where Chromium ignores {@code TZ}.
     */
    public java.util.Optional<java.time.ZoneId> timeZone() {
        return java.util.Optional.ofNullable(timeZone);
    }

    /**
     * Encodes non-default options into the {@code --vlx-engine} host command-line argument (internal wire format).
     *
     * <p>Uses the same escaping rules as {@link BrowserSettings#encode()}.
     */
    public String encode() {
        Map<String, String> pairs = new LinkedHashMap<>();
        putText(pairs, "user-agent", userAgent);
        putText(pairs, "locale", language);
        putText(pairs, "accept-languages", acceptLanguages);
        if (incognito) {
            pairs.put("incognito", "1");
        }
        if (diskCacheSize > 0) {
            pairs.put("disk-cache-size", Long.toString(diskCacheSize));
        }
        if (!webSecurityEnabled) {
            pairs.put("no-web-security", "1");
        }
        if (fileAccessFromFilesAllowed) {
            pairs.put("file-access-from-files", "1");
        }
        if (!gpuEnabled) {
            pairs.put("no-gpu", "1");
        }
        if (autoplayAllowed) {
            pairs.put("autoplay", "1");
        }
        if (!insecureOriginsTreatedAsSecure.isEmpty()) {
            pairs.put("insecure-origins", String.join(",", insecureOriginsTreatedAsSecure));
        }
        if (rendererHangTimeout != null && !rendererHangTimeout.isZero()) {
            pairs.put("hang-timeout", Long.toString(rendererHangTimeout.toMillis()));
        }
        if (passwordStore != null) {
            pairs.put("password-store", passwordStore.switchValue());
        }
        pairs.put("no-media-routing", mediaRoutingEnabled ? "0" : "1");
        if (sandboxDisabled) {
            pairs.put("no-sandbox", "1");
        }
        if (dnsOverHttpsDisabled) {
            pairs.put("no-dns-over-https", "1");
        }
        if (dnsQuickCheckDisabled) {
            pairs.put("no-dns-quick-check", "1");
        }
        if (timeZone != null) {
            pairs.put("time-zone", timeZone.getId());
        }

        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : pairs.entrySet()) {
            append(sb, entry.getKey(), entry.getValue());
        }
        // Multiple "switch" entries may appear, so append each switch after the map entries.
        for (String item : switches) {
            // Strip leading "--" (used by JxBrowser's convention) because the native host prefixes "--" itself.
            append(sb, "switch", item.startsWith("--") ? item.substring(2) : item);
        }
        return sb.toString();
    }

    private static void append(StringBuilder sb, String key, String value) {
        if (sb.length() > 0) {
            sb.append(';');
        }
        sb.append(key).append('=').append(value.replace("%", "%25").replace(";", "%3B"));
    }

    private static void putText(Map<String, String> pairs, String key, String value) {
        if (value != null && !value.isEmpty()) {
            pairs.put(key, value);
        }
    }

    /** Built-in Chromium schemes whose requests cannot be intercepted via custom scheme callbacks. */
    private static final java.util.Set<String> BUILT_IN_SCHEMES = java.util.Set.of("about", "blob", "chrome", "chrome-extension",
            "chrome-untrusted", "data", "devtools", "file", "filesystem", "ftp", "javascript", "mailto", "ws", "wss");

    /** Scheme request interception callbacks registered via {@link Builder#addScheme}, in insertion order. */
    public java.util.Map<io.vlinx.webview.net.Scheme, io.vlinx.webview.net.callback.InterceptUrlRequestCallback> schemes() {
        return schemes;
    }

    /** Builder for {@link EngineOptions}. Unset options retain the engine's defaults. */
    public static final class Builder {

        private RenderingMode renderingMode = RenderingMode.OFF_SCREEN;

        private String googleApiKey;
        private String googleDefaultClientId;
        private String googleDefaultClientSecret;
        private java.time.Duration rendererHangTimeout = java.time.Duration.ZERO;
        private PasswordStore passwordStore;
        private boolean mediaRoutingEnabled;
        private boolean sandboxDisabled;
        private boolean dnsOverHttpsDisabled;
        private boolean dnsQuickCheckDisabled;
        private java.time.ZoneId timeZone;

        private Language languageValue;
        private Integer remoteDebuggingPort;
        private java.nio.file.Path userDataDir;
        private java.nio.file.Path chromiumDir;
        private final java.util.Map<io.vlinx.webview.net.Scheme, io.vlinx.webview.net.callback.InterceptUrlRequestCallback> schemes =
                new java.util.LinkedHashMap<>();
        private String userAgent = "";
        private String language = "";
        private String acceptLanguages = "";
        private boolean incognito;
        private long diskCacheSize;
        private boolean webSecurityEnabled = true;
        private boolean fileAccessFromFilesAllowed;
        private boolean gpuEnabled = true;
        private boolean autoplayAllowed;
        private final List<String> insecureOrigins = new ArrayList<>();
        private final List<String> switches = new ArrayList<>();

        /** Sets a custom {@code User-Agent} string. */
        public Builder userAgent(String value) {
            this.userAgent = value == null ? "" : value;
            return this;
        }

        /** Sets the UI language tag, such as {@code "zh-CN"} or {@code "en-US"}. */
        public Builder language(String value) {
            this.language = value == null ? "" : value;
            this.languageValue = null;
            return this;
        }

        /**
         * Sets the UI language.
         *
         * @throws NullPointerException if {@code value} is {@code null}
         */
        public Builder language(Language value) {
            this.languageValue = java.util.Objects.requireNonNull(value, "language");
            this.language = value.cefLocale();
            return this;
        }

        /**
         * Opens a Chrome DevTools remote debugging port when {@code BrowserOptions.devToolsPort} is not set.
         *
         * @throws IllegalArgumentException if {@code port} is outside {@code 1..65535}
         */
        public Builder remoteDebuggingPort(int port) {
            if (port < 1 || port > 65535) throw new IllegalArgumentException("Port must be between 1 and 65535: " + port);
            this.remoteDebuggingPort = port;
            return this;
        }

        /** Enables incognito mode (equivalent to {@code incognito(true)}). */
        public Builder enableIncognito() {
            return incognito(true);
        }

        /** Disables same-origin web security (equivalent to {@code webSecurityEnabled(false)}). */
        public Builder disableWebSecurity() {
            return webSecurityEnabled(false);
        }

        /** Allows {@code file://} pages to read other local files (equivalent to {@code fileAccessFromFilesAllowed(true)}). */
        public Builder allowFileAccessFromFiles() {
            return fileAccessFromFilesAllowed(true);
        }

        /** Allows media to autoplay without user interaction (equivalent to {@code autoplayAllowed(true)}). */
        public Builder enableAutoplay() {
            return autoplayAllowed(true);
        }

        /** Disables GPU hardware acceleration (equivalent to {@code gpuEnabled(false)}). */
        public Builder disableGpu() {
            return gpuEnabled(false);
        }

        /**
         * Treats the given HTTP origins as secure contexts ({@code isSecureContext == true}), e.g., {@code "http://example.com:8080"}.
         *
         * @throws NullPointerException if {@code origins} or any element is {@code null}
         */
        public Builder treatInsecureOriginAsSecure(String... origins) {
            for (String origin : origins) insecureOrigins.add(java.util.Objects.requireNonNull(origin, "origin"));
            return this;
        }

        /** Sets the {@code Accept-Language} HTTP request header value, e.g., {@code "zh-CN,zh;q=0.9"}. */
        public Builder acceptLanguages(String value) {
            this.acceptLanguages = value == null ? "" : value;
            return this;
        }

        /**
         * Enables or disables incognito mode so cookies, {@code localStorage}, and HTTP cache live
         * strictly in memory and are discarded when the host process exits.
         *
         * <p>Implemented by omitting the disk cache path in CEF while still using
         * {@code BrowserOptions.runtimeDirectory} for shared memory and control sockets.
         */
        public Builder incognito(boolean value) {
            this.incognito = value;
            return this;
        }

        /**
         * Sets the maximum disk cache size in bytes.
         *
         * @throws IllegalArgumentException if {@code bytes <= 0}
         */
        public Builder diskCacheSize(long bytes) {
            if (bytes <= 0) throw new IllegalArgumentException("disk cache size must be positive: " + bytes);
            this.diskCacheSize = bytes;
            return this;
        }

        /**
         * Enables or disables same-origin web security.
         *
         * <p><b>Disabling web security allows pages to read cross-origin data arbitrarily.</b>
         * Disable only in controlled local development scenarios.
         */
        public Builder webSecurityEnabled(boolean value) {
            this.webSecurityEnabled = value;
            return this;
        }

        /** Sets whether {@code file://} pages may read other local files. */
        public Builder fileAccessFromFilesAllowed(boolean value) {
            this.fileAccessFromFilesAllowed = value;
            return this;
        }

        /** Enables or disables GPU hardware acceleration (disabling falls back to software rasterization). */
        public Builder gpuEnabled(boolean value) {
            this.gpuEnabled = value;
            return this;
        }

        /** Sets whether media may autoplay without a user gesture. */
        public Builder autoplayAllowed(boolean value) {
            this.autoplayAllowed = value;
            return this;
        }

        /** Treats an HTTP origin as a secure context like HTTPS (e.g., {@code "http://example.com"}). */
        public Builder insecureOriginTreatedAsSecure(String origin) {
            this.insecureOrigins.add(origin);
            return this;
        }

        /**
         * Sets the Google API key.
         *
         * @throws NullPointerException     if {@code value} is {@code null}
         * @throws IllegalArgumentException if {@code value} is empty
         */
        public Builder googleApiKey(String value) {
            java.util.Objects.requireNonNull(value, "googleApiKey");
            if (value.isEmpty()) throw new IllegalArgumentException("googleApiKey must not be empty");
            this.googleApiKey = value;
            return this;
        }

        /**
         * Sets the Google default OAuth client ID.
         *
         * @throws NullPointerException     if {@code value} is {@code null}
         * @throws IllegalArgumentException if {@code value} is empty
         */
        public Builder googleDefaultClientId(String value) {
            java.util.Objects.requireNonNull(value, "googleDefaultClientId");
            if (value.isEmpty()) throw new IllegalArgumentException("googleDefaultClientId must not be empty");
            this.googleDefaultClientId = value;
            return this;
        }

        /**
         * Sets the Google default OAuth client secret.
         *
         * @throws NullPointerException     if {@code value} is {@code null}
         * @throws IllegalArgumentException if {@code value} is empty
         */
        public Builder googleDefaultClientSecret(String value) {
            java.util.Objects.requireNonNull(value, "googleDefaultClientSecret");
            if (value.isEmpty()) throw new IllegalArgumentException("googleDefaultClientSecret must not be empty");
            this.googleDefaultClientSecret = value;
            return this;
        }

        /** Configures whether and when to terminate an unresponsive render process; see {@link EngineOptions#rendererHangTimeout()}. */
        public Builder rendererHangTimeout(java.time.Duration value) {
            this.rendererHangTimeout = java.util.Objects.requireNonNull(value);
            return this;
        }

        public Builder passwordStore(PasswordStore value) {
            this.passwordStore = value;
            return this;
        }

        /**
         * Directory containing the native host executable and Chromium binaries, searched when
         * {@code BrowserOptions} does not specify {@code hostExecutable} directly.
         *
         * @throws NullPointerException if {@code value} is {@code null}
         */
        public Builder chromiumDir(java.nio.file.Path value) {
            this.chromiumDir = java.util.Objects.requireNonNull(value, "chromiumDir");
            return this;
        }

        /**
         * Directory for persistent user data across restarts. Stored as supplied (relative paths resolve
         * against the working directory at startup). Only one host process may open a given directory at a time.
         *
         * @throws NullPointerException if {@code value} is {@code null}
         */
        public Builder userDataDir(java.nio.file.Path value) {
            this.userDataDir = java.util.Objects.requireNonNull(value, "userDataDir");
            return this;
        }

        /** Enables media routing (Cast and Presentation API); equivalent to {@code mediaRoutingEnabled(true)}. */
        public Builder enableMediaRouting() {
            return mediaRoutingEnabled(true);
        }

        public Builder mediaRoutingEnabled(boolean value) {
            this.mediaRoutingEnabled = value;
            return this;
        }

        /**
         * Registers an {@link io.vlinx.webview.net.callback.InterceptUrlRequestCallback} for {@code scheme}
         * (replacing any previous callback for the same scheme). Supports {@code http}, {@code https}, and
         * custom schemes (whose names must consist of lowercase letters, digits, and hyphens and are automatically
         * registered with the engine).
         *
         * @throws NullPointerException     if {@code scheme} or {@code callback} is {@code null}
         * @throws IllegalArgumentException if {@code scheme} is a non-interceptable built-in scheme (such as {@code about}, {@code data}, {@code file}, or {@code javascript})
         */
        public Builder addScheme(io.vlinx.webview.net.Scheme scheme, io.vlinx.webview.net.callback.InterceptUrlRequestCallback callback) {
            java.util.Objects.requireNonNull(scheme, "scheme");
            java.util.Objects.requireNonNull(callback, "callback");
            String name = scheme.name();
            boolean web = name.equals("http") || name.equals("https");
            if (!web && (BUILT_IN_SCHEMES.contains(name) || !name.matches("[a-z0-9-]+"))) {
                throw new IllegalArgumentException("requests of scheme '" + name + "' cannot be intercepted");
            }
            schemes.put(scheme, callback);
            return this;
        }

        /**
         * Disables the Chromium sandbox. Corresponds to JxBrowser's {@code EngineOptions.Builder.disableSandbox()}.
         *
         * <p>The sandbox restricts render processes from accessing files, opening network sockets, or
         * spawning processes directly. Disabling it removes process isolation, so keep the sandbox enabled
         * whenever loading untrusted external or user-supplied web content.
         *
         * <p>Applies on macOS, Windows x64, and Linux x64; see {@link EngineOptions#isSandboxDisabled()}.
         */
        public Builder disableSandbox() {
            this.sandboxDisabled = true;
            return this;
        }

        /** Enables or disables the Chromium sandbox (passing {@code false} keeps the sandbox enabled). */
        public Builder sandboxDisabled(boolean value) {
            this.sandboxDisabled = value;
            return this;
        }

        /** Disables DNS over HTTPS (equivalent to {@code dnsOverHttpsDisabled(true)}). */
        public Builder disableDnsOverHttps() {
            return dnsOverHttpsDisabled(true);
        }

        public Builder dnsOverHttpsDisabled(boolean value) {
            this.dnsOverHttpsDisabled = value;
            return this;
        }

        /** Disables the WPAD DNS quick check prior to proxy auto-discovery (equivalent to {@code dnsQuickCheckDisabled(true)}). */
        public Builder disableDnsQuickCheck() {
            return dnsQuickCheckDisabled(true);
        }

        public Builder dnsQuickCheckDisabled(boolean value) {
            this.dnsQuickCheckDisabled = value;
            return this;
        }

        public Builder timeZone(java.time.ZoneId value) {
            this.timeZone = value;
            return this;
        }

        /**
         * Appends a custom Chromium command-line switch such as {@code "disable-features=X"} or
         * {@code "enable-logging"} (leading {@code --} is optional and stripped automatically).
         */
        public Builder addSwitch(String value) {
            this.switches.add(value);
            return this;
        }

        public EngineOptions build() {
            return new EngineOptions(this);
        }
    }
}
