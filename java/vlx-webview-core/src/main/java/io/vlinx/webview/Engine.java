package io.vlinx.webview;

import io.vlinx.webview.protocol.ControlChannel;
import io.vlinx.webview.protocol.Message;
import io.vlinx.webview.protocol.MessageType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A Chromium engine instance backed by a single native host process capable of hosting multiple
 * {@link Browser} instances that share user data (cookies, local storage, HTTP cache) across profiles.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.engine.Engine}.
 *
 * <p>While {@link Browser#launch} spawns a dedicated host process per browser, {@code Engine} hosts
 * multiple browsers inside one shared process and shares profile data without redundant processes.
 * Engine mode is supported on macOS, Windows, and Linux.
 */
public final class Engine implements Closeable, io.vlinx.webview.event.Observable<io.vlinx.webview.engine.event.EngineEvent> {

    /** Timeout waiting for the native host to accept the engine control channel. */
    private static final Duration STARTUP_TIMEOUT = Duration.ofSeconds(30);

    private final EngineOptions options;
    private final Path host;
    private final Path directory;
    private final Path socketDirectory;
    private final Path claimedUserDataDir;
    private final String jsObjectName;
    private final List<String> customSchemes;
    private final Process process;
    private final ExecutorService executor;
    private final ControlChannel channel;
    private final List<Browser> browsers = new CopyOnWriteArrayList<>();
    private final io.vlinx.webview.profile.Profiles profiles;
    /** Lazily opened per-profile service channels. */
    private final java.util.Map<io.vlinx.webview.profile.Profile, ProfileServices> services = new java.util.concurrent.ConcurrentHashMap<>();
    private volatile Thread eventThread;
    /** Engine-wide color-scheme preference set via {@link #setTheme}, inherited by newly created browsers. */
    private volatile Theme theme = Theme.SYSTEM;
    /** Per-profile download sources across all browsers opened on that profile (including closed ones), aggregated by profile-level {@code downloads().list()}. */
    private final java.util.Map<io.vlinx.webview.profile.Profile, List<io.vlinx.webview.download.Downloads>> downloadSources =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.Map<io.vlinx.webview.profile.Profile, io.vlinx.webview.download.Downloads> profileDownloads =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** Profile-scoped zoom levels; see {@code ProfileBackend.zoomLevels}. */
    private final java.util.Map<io.vlinx.webview.profile.Profile, io.vlinx.webview.zoom.ZoomLevels> profileZoomLevels =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** Profile-scoped permission callbacks; see {@code ProfileBackend.permissions}. */
    private final java.util.Map<io.vlinx.webview.profile.Profile, io.vlinx.webview.permission.Permissions> profilePermissions =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** Deleted profile directories queued for final cleanup after Chromium exits and flushes any remaining writes. */
    private final List<Path> deletedProfileDirectories = new CopyOnWriteArrayList<>();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final EventSubscriptions<io.vlinx.webview.engine.event.EngineEvent> subscriptions = new EventSubscriptions<>();
    private final AtomicBoolean closedFired = new AtomicBoolean();

    /**
     * Starts a new engine with the specified {@code renderingMode} and default options.
     *
     * @throws NullPointerException       if {@code renderingMode} is {@code null}
     * @throws MissingDependencyException if the native host executable cannot be found
     * @throws IllegalStateException      if the host process fails to start
     */
    public static Engine newInstance(RenderingMode renderingMode) {
        return newInstance(EngineOptions.newBuilder(renderingMode).build());
    }

    /**
     * Starts a new engine configured with {@code options}. Resolves the native host from
     * {@link EngineOptions#chromiumDir()}, falling back to system property {@code vlxwebview.host},
     * environment variable {@code VLXWEBVIEW_HOST}, or bundled classpath binary JARs. Stores user data
     * under {@link EngineOptions#userDataDir()}, or inside an ephemeral runtime directory deleted on close.
     *
     * @throws NullPointerException       if {@code options} is {@code null}
     * @throws MissingDependencyException if the native host executable cannot be found or lacks execute permission
     * @throws IllegalStateException      if {@code userDataDir} is already locked by another instance, or the host fails to start
     */
    public static Engine newInstance(EngineOptions options) {
        Objects.requireNonNull(options, "options");
        // When neither chromiumDir nor vlxwebview.host is set, extract the bundled platform binary JAR into the default directory.
        Path host = ChromiumBinaries.resolveHost(options.chromiumDir());
        if (host == null || !Files.isRegularFile(host)) {
            throw new MissingDependencyException("Host executable not found: " + host
                    + ". Add the platform binary JAR to dependencies (e.g., io.vlinx.webview:vlx-webview-mac-arm), "
                    + "set EngineOptions.chromiumDir(dir), or specify -Dvlxwebview.host=<path>");
        }
        if (!Files.isExecutable(host)) {
            throw new MissingDependencyException("Host executable is not executable: " + host);
        }
        Path claimed = null;
        if (options.userDataDir() != null) {
            claimed = options.userDataDir().toAbsolutePath().normalize();
            if (!Browser.claimUserDataDir(claimed)) {
                throw new IllegalStateException("User data directory is already in use by another instance: " + claimed
                        + "; Chromium does not allow two processes to open the same directory simultaneously");
            }
        }
        try {
            return new Engine(options, host, claimed);
        } catch (IOException e) {
            if (claimed != null) Browser.releaseUserDataDir(claimed);
            throw new IllegalStateException("Failed to start engine: " + e.getMessage(), e);
        } catch (RuntimeException | Error e) {
            if (claimed != null) Browser.releaseUserDataDir(claimed);
            throw e;
        }
    }

    private Engine(EngineOptions options, Path host, Path claimedUserDataDir) throws IOException {
        this.options = options;
        this.host = host;
        this.claimedUserDataDir = claimedUserDataDir;
        BrowserOptions template = BrowserOptions.builder().hostExecutable(host).engine(options).build();
        this.jsObjectName = template.jsObjectName();
        this.customSchemes = Browser.allCustomSchemes(template);
        String id = "engine-" + BrowserOptions.generateInstanceId();
        this.directory = BrowserOptions.defaultRuntimeDirectory().resolve(id);
        Files.createDirectories(directory);
        Path cachePath = claimedUserDataDir != null ? claimedUserDataDir : directory.resolve("cef-cache");
        Files.createDirectories(cachePath);
        // The default profile maps to the engine's global request context (cachePath itself); named profiles live under vlx-profile-<name>.
        this.profiles = io.vlinx.webview.profile.Profiles.forEngine(cachePath, "vlx-profile-", new ProfileBackend());
        this.socketDirectory = Browser.controlSocketDirectory(directory);
        Path socketPath = socketDirectory.resolve("control.sock");

        List<String> command = new ArrayList<>();
        command.add(host.toString());
        command.add("--vlx-engine-socket=" + socketPath);
        command.add("--vlx-instance-id=" + id);
        command.add("--vlx-cache-path=" + cachePath);
        command.add("--vlx-js-object=" + jsObjectName);
        command.add("--vlx-devtools-port=" + Browser.resolveDevToolsPort(options.remoteDebuggingPort().orElse(-1)));
        for (String scheme : customSchemes) {
            command.add("--vlx-scheme=" + scheme);
        }
        String engine = options.encode();
        if (!engine.isEmpty()) {
            command.add("--vlx-engine=" + engine);
        }
        ProcessBuilder builder = new ProcessBuilder(command);
        // Chromium reads Google API credentials and TZ from environment variables.
        options.googleApiKey().ifPresent(v -> builder.environment().put("GOOGLE_API_KEY", v));
        options.googleDefaultClientId().ifPresent(v -> builder.environment().put("GOOGLE_DEFAULT_CLIENT_ID", v));
        options.googleDefaultClientSecret().ifPresent(v -> builder.environment().put("GOOGLE_DEFAULT_CLIENT_SECRET", v));
        options.timeZone().ifPresent(zone -> builder.environment().put("TZ", zone.getId()));
        builder.redirectErrorStream(true);
        builder.redirectOutput(directory.resolve("host.log").toFile());
        this.process = builder.start();
        this.executor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "vlx-" + id + "-events");
            thread.setDaemon(true);
            eventThread = thread;
            return thread;
        });
        try {
            this.channel = ControlChannel.connect(socketPath, STARTUP_TIMEOUT, "vlx-" + id, executor,
                    new ControlChannel.Handler() {
                        @Override
                        public void onEvent(Message message) {
                            // No events are currently emitted on the engine-level control channel.
                        }

                        @Override
                        public void onDisconnected(Throwable cause) {
                            // Disconnection indicates the host closed the socket; crash vs. clean close is determined in hostExited().
                        }
                    }, process, directory.resolve("startup-error.txt"));
            process.onExit().thenRun(this::hostExited);
        } catch (IOException e) {
            process.destroyForcibly();
            executor.shutdownNow();
            throw new IOException(e.getMessage() + "; host log at " + directory.resolve("host.log"), e);
        }
    }

    /** Profiles managed by this engine (default, named, and incognito). Multiple browsers on the same profile share cookies and storage. */
    public io.vlinx.webview.profile.Profiles profiles() {
        return profiles;
    }

    /** Internal backend implementing profile creation, deletion (CEF request contexts), and browser instantiation. */
    private final class ProfileBackend implements io.vlinx.webview.profile.Profiles.Backend {
        @Override
        public Engine engine() {
            return Engine.this;
        }

        @Override
        public int newProfile(Path directory) {
            if (closed.get()) throw new IllegalStateException("Engine is already closed");
            byte[] body = new io.vlinx.webview.protocol.BodyWriter()
                    .string(directory == null ? "" : directory.toAbsolutePath().normalize().toString()).toBytes();
            Message reply = engineRequest(MessageType.ENGINE_NEW_PROFILE, body, "create profile");
            return new io.vlinx.webview.protocol.BodyReader(reply.body()).i32();
        }

        @Override
        public io.vlinx.webview.net.CookieStore cookieStore(io.vlinx.webview.profile.Profile profile) {
            return services(profile).network.cookies();
        }

        @Override
        public io.vlinx.webview.user.UserDataProfiles userDataProfiles(io.vlinx.webview.profile.Profile profile) {
            return services(profile).userDataProfiles;
        }

        @Override
        public io.vlinx.webview.extensions.Extensions extensions(io.vlinx.webview.profile.Profile profile) {
            return services(profile).extensions;
        }

        @Override
        public io.vlinx.webview.plugin.Plugins plugins(io.vlinx.webview.profile.Profile profile) {
            return services(profile).plugins;
        }

        @Override
        public io.vlinx.webview.card.CreditCards creditCards(io.vlinx.webview.profile.Profile profile) {
            return services(profile).creditCards;
        }

        @Override
        public io.vlinx.webview.password.PasswordStore passwordStore(io.vlinx.webview.profile.Profile profile) {
            return services(profile).passwordStore;
        }

        @Override
        public io.vlinx.webview.net.Network network(io.vlinx.webview.profile.Profile profile) {
            return services(profile).network;
        }

        @Override
        public io.vlinx.webview.download.Downloads downloads(io.vlinx.webview.profile.Profile profile) {
            if (closed.get()) throw new IllegalStateException("Engine is already closed");
            return profileDownloads.computeIfAbsent(profile, key -> {
                io.vlinx.webview.download.Downloads downloads = io.vlinx.webview.download.Downloads.forProfile(() -> {
                    List<io.vlinx.webview.download.Download> all = new ArrayList<>();
                    for (io.vlinx.webview.download.Downloads one : downloadSources.getOrDefault(key, List.of())) all.addAll(one.list());
                    return all;
                });
                downloads.profile(key);
                return downloads;
            });
        }

        @Override
        public io.vlinx.webview.zoom.ZoomLevels zoomLevels(io.vlinx.webview.profile.Profile profile) {
            if (closed.get()) throw new IllegalStateException("Engine is already closed");
            return profileZoomLevels.computeIfAbsent(profile, key -> {
                io.vlinx.webview.zoom.ZoomLevels levels = io.vlinx.webview.zoom.ZoomLevels.forProfile(level -> {
                    for (Browser browser : key.browsers()) browser.zoom().zoomLevels().defaultLevel(level);
                });
                for (Browser browser : key.browsers()) levels.forward(browser.zoom().zoomLevels());
                levels.profile(key);
                return levels;
            });
        }

        @Override
        public io.vlinx.webview.permission.Permissions permissions(io.vlinx.webview.profile.Profile profile) {
            if (closed.get()) throw new IllegalStateException("Engine is already closed");
            return profilePermissions.computeIfAbsent(profile, key -> {
                // Profile-scoped permissions store callbacks in Java and replicate them to every existing and newly created browser on the profile.
                io.vlinx.webview.permission.Permissions permissions = new io.vlinx.webview.permission.Permissions(
                        (type, body) -> java.util.concurrent.CompletableFuture.completedFuture(new Message(MessageType.OK, 0, new byte[0])));
                permissions.profile(key);
                permissions.onCallbacksChanged(() -> {
                    for (Browser browser : key.browsers()) permissions.copyCallbacksTo(browser.permissions());
                });
                return permissions;
            });
        }

        @Override
        public io.vlinx.webview.net.proxy.Proxy proxy(io.vlinx.webview.profile.Profile profile) {
            return services(profile).network.proxy();
        }

        @Override
        public io.vlinx.webview.cache.HttpCache httpCache(io.vlinx.webview.profile.Profile profile) {
            return services(profile).httpCache;
        }

        @Override
        public io.vlinx.webview.cache.HttpAuthCache httpAuthCache(io.vlinx.webview.profile.Profile profile) {
            return services(profile).httpAuthCache;
        }

        @Override
        public void deleteProfile(io.vlinx.webview.profile.Profile profile, int id) {
            ProfileServices open = services.remove(profile);
            if (open != null) open.channel.close();
            if (profile.directory() != null) deletedProfileDirectories.add(profile.directory());
            if (id < 1 || closed.get()) return;
            engineRequest(MessageType.ENGINE_DELETE_PROFILE, new io.vlinx.webview.protocol.BodyWriter().i32(id).toBytes(), "delete profile");
        }

        @Override
        public Browser newBrowser(io.vlinx.webview.profile.Profile profile) {
            return Engine.this.newBrowser(BrowserOptions.builder().hostExecutable(host).engine(options).profile(profile).build());
        }
    }

    /**
     * Per-profile service channel backed by a browserless host client bound to the profile's request context.
     * Supports page-independent operations (cookies, HTTP cache, auth cache, autofill stores) even when no
     * browser is open on the profile.
     */
    private static final class ProfileServices {
        final ControlChannel channel;
        /** Profile password store routed over the profile service channel so it works with zero open browsers. */
        final io.vlinx.webview.password.PasswordStore passwordStore;
        final io.vlinx.webview.net.Network network;
        final io.vlinx.webview.cache.HttpCache httpCache;
        final io.vlinx.webview.cache.HttpAuthCache httpAuthCache;
        final io.vlinx.webview.user.UserDataProfiles userDataProfiles;
        final io.vlinx.webview.card.CreditCards creditCards;
        final io.vlinx.webview.plugin.Plugins plugins;
        final io.vlinx.webview.extensions.Extensions extensions;

        ProfileServices(io.vlinx.webview.profile.Profile profile, ControlChannel channel, java.util.function.BooleanSupplier mustNotBlock) {
            this.channel = channel;
            this.network = new io.vlinx.webview.net.Network(new io.vlinx.webview.net.NetTransport() {
                @Override
                public java.util.concurrent.CompletableFuture<Message> send(int type, byte[] body) {
                    return channel.request(type, body);
                }

                @Override
                public boolean isReaderThread() {
                    return mustNotBlock.getAsBoolean();
                }
            });
            this.httpCache = new io.vlinx.webview.cache.HttpCache(channel::request);
            this.httpAuthCache = new io.vlinx.webview.cache.HttpAuthCache(channel::request, mustNotBlock);
            // Autofill addresses and credit cards belong to the profile and are read/written via the profile's request context.
            this.userDataProfiles = new io.vlinx.webview.user.UserDataProfiles(channel::request);
            this.userDataProfiles.blockingGuard(mustNotBlock);
            this.creditCards = new io.vlinx.webview.card.CreditCards(channel::request);
            this.passwordStore = new io.vlinx.webview.password.PasswordStore(channel::request);
            this.creditCards.blockingGuard(mustNotBlock);
            this.extensions = new io.vlinx.webview.extensions.Extensions(channel::request, mustNotBlock);
            this.plugins = new io.vlinx.webview.plugin.Plugins(
                    new io.vlinx.webview.plugin.PluginSettings(channel::request, network, mustNotBlock));
        }
    }

    private ProfileServices services(io.vlinx.webview.profile.Profile profile) {
        if (closed.get()) throw new IllegalStateException("Engine is already closed");
        return services.computeIfAbsent(profile, this::openServices);
    }

    private ProfileServices openServices(io.vlinx.webview.profile.Profile profile) {
        int id = profile.engineProfileId();
        try {
            Path serviceDirectory = Files.createDirectories(directory.resolve("profile-service-" + id));
            Path socketPath = Browser.controlSocketDirectory(serviceDirectory).resolve("control.sock");
            byte[] body = new io.vlinx.webview.protocol.BodyWriter().i32(id).string(socketPath.toString()).toBytes();
            engineRequest(MessageType.ENGINE_PROFILE_SERVICE, body, "open profile service");
            ControlChannel serviceChannel = ControlChannel.connect(socketPath, STARTUP_TIMEOUT, "vlx-profile-" + id, executor,
                    new ControlChannel.Handler() {
                        @Override
                        public void onEvent(Message message) {
                            // Events on the profile service channel are not currently forwarded externally.
                        }

                        @Override
                        public void onDisconnected(Throwable cause) {
                            services.remove(profile);
                        }
                    });
            ProfileServices opened = new ProfileServices(profile, serviceChannel, () -> Thread.currentThread() == eventThread);
            opened.network.profile(profile);
            opened.httpCache.profile(profile);
            opened.httpAuthCache.profile(profile);
            opened.extensions.profile(profile);
            opened.plugins.profile(profile);
            opened.passwordStore.profile(profile);
            // Replicate profile-level network callbacks and forward subscribed events across existing browsers; applyProfileCallbacks wires newly opened browsers.
            opened.network.onCallbacksChanged(() -> {
                for (Browser browser : profile.browsers()) opened.network.copyCallbacksTo(browser.network());
            });
            opened.network.onEventSubscribed(eventClass -> {
                for (Browser browser : profile.browsers()) opened.network.forwardFrom(browser.network(), eventClass);
            });
            return opened;
        } catch (IOException e) {
            throw new IllegalStateException("Failed to open service channel for profile '" + profile.name() + "': " + e.getMessage(), e);
        }
    }

    /** Proxy configuration of the default profile (shorthand for {@code profiles().defaultProfile().proxy()}). */
    public io.vlinx.webview.net.proxy.Proxy proxy() {
        return profiles.defaultProfile().proxy();
    }

    /** Cookie store of the default profile (shorthand for {@code profiles().defaultProfile().cookieStore()}). */
    public io.vlinx.webview.net.CookieStore cookieStore() {
        return profiles.defaultProfile().cookieStore();
    }

    /** HTTP cache of the default profile (shorthand for {@code profiles().defaultProfile().httpCache()}). */
    public io.vlinx.webview.cache.HttpCache httpCache() {
        return profiles.defaultProfile().httpCache();
    }

    /** HTTP authentication cache of the default profile (shorthand for {@code profiles().defaultProfile().httpAuthCache()}). */
    public io.vlinx.webview.cache.HttpAuthCache httpAuthCache() {
        return profiles.defaultProfile().httpAuthCache();
    }

    private Message engineRequest(int type, byte[] body, String what) {
        try {
            return channel.request(type, body).get(STARTUP_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.ExecutionException e) {
            throw new IllegalStateException("Engine failed to " + what + ": " + e.getCause().getMessage(), e.getCause());
        } catch (java.util.concurrent.TimeoutException e) {
            throw new IllegalStateException("Engine timed out trying to " + what, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for engine to " + what, e);
        }
    }

    /** Returns the {@link EngineOptions} used to start this engine. */
    public EngineOptions options() {
        return options;
    }

    /**
     * Opens a new browser in this engine using the default profile and default browser options (1280x800, {@code about:blank}).
     *
     * @throws IllegalStateException if the engine is already closed or the host fails to create the browser
     */
    public Browser newBrowser() {
        return newBrowser(BrowserOptions.builder().hostExecutable(host).engine(options).profile(profiles.defaultProfile()).build());
    }

    /**
     * Opens a new browser in this engine with the given {@code renderingMode}.
     *
     * @throws NullPointerException  if {@code renderingMode} is {@code null}
     * @throws IllegalStateException if the engine is already closed or the host fails to create the browser
     */
    public Browser newBrowser(RenderingMode renderingMode) {
        return newBrowser(BrowserOptions.builder().hostExecutable(host).engine(options).profile(profiles.defaultProfile())
                .renderingMode(renderingMode).build());
    }

    /**
     * Opens a new browser in this engine with {@code options}. Host executable and {@link EngineOptions}
     * are inherited from this engine; any specified profile must belong to {@link #profiles()} (defaulting
     * to the default profile when omitted); engine-wide settings (JavaScript bridge object name and custom
     * schemes) must match this engine's configuration.
     *
     * @throws NullPointerException     if {@code options} is {@code null}
     * @throws IllegalArgumentException if {@code options} requests per-browser overrides unsupported in engine mode
     * @throws IllegalStateException    if the engine is already closed or the host fails to create the browser
     */
    public Browser newBrowser(BrowserOptions options) {
        Objects.requireNonNull(options, "options");
        if (closed.get()) throw new IllegalStateException("Engine is already closed");
        io.vlinx.webview.profile.Profile profile = options.profile() != null ? options.profile() : profiles.defaultProfile();
        if (profile.engine() != this) {
            throw new IllegalArgumentException("Profile '" + profile.name() + "' does not belong to this engine");
        }
        if (options.sharedTexture()) {
            throw new IllegalArgumentException("Shared texture is not supported in engine mode");
        }
        if (!options.jsObjectName().equals(jsObjectName)) {
            throw new IllegalArgumentException("JavaScript global object name is engine-scoped; this engine uses '" + jsObjectName + "'");
        }
        if (!customSchemes.containsAll(options.customSchemes())) {
            throw new IllegalArgumentException("Custom schemes must be declared at engine startup (EngineOptions.addScheme); this engine registered " + customSchemes);
        }
        BrowserOptions effective = options.inEngine(host, this.options, profile);
        Browser browser;
        try {
            browser = Browser.launchInEngine(this, effective, process, directory, channel);
        } catch (IOException e) {
            throw new IllegalStateException("Engine failed to create browser: " + e.getMessage(), e);
        }
        applyProfileCallbacks(browser, profile);
        browsers.add(browser);
        if (closed.get()) {
            browser.close();
            throw new IllegalStateException("Engine is already closed");
        }
        return browser;
    }

    /** Adopts a host-created popup browser requested by {@code opener}, inheriting opener options and registering it under this engine. */
    Browser adoptPopup(Browser opener, Path instanceDirectory, Path shmPath, Path socketPath, int width, int height)
            throws IOException {
        if (closed.get()) throw new IllegalStateException("Engine is already closed");
        BrowserOptions from = opener.options();
        BrowserOptions.Builder builder = BrowserOptions.builder()
                .hostExecutable(host)
                .size(width, height)
                .deviceScaleFactor(from.deviceScaleFactor())
                .domTimeout(from.domTimeout())
                .startupTimeout(from.startupTimeout())
                .jsObjectName(from.jsObjectName())
                .popupPolicy(from.popupPolicy())
                .frameRate(from.frameRate())
                .settings(from.settings())
                .engine(options);
        if (from.callbackExecutor() != null) builder.callbackExecutor(from.callbackExecutor());
        BrowserOptions popupOptions = builder.build().inEngine(host, options, from.profile());
        Browser popup = Browser.adoptInEngine(this, popupOptions, process, instanceDirectory, shmPath, socketPath);
        popup.openerBrowser(opener);
        applyProfileCallbacks(popup, from.profile());
        browsers.add(popup);
        return popup;
    }

    /** Applies profile-level callbacks, subscriptions, theme, and zoom defaults to a newly opened browser on {@code profile}. */
    private void applyProfileCallbacks(Browser browser, io.vlinx.webview.profile.Profile profile) {
        ProfileServices opened = services.get(profile);
        if (opened != null) {
            opened.network.copyCallbacksTo(browser.network());
            for (var eventClass : opened.network.subscribedEventClasses()) opened.network.forwardFrom(browser.network(), eventClass);
        }
        Theme current = theme;
        if (current != Theme.SYSTEM) {
            io.vlinx.webview.protocol.SyncWait.await(browser.theme(current), () -> false, "set theme");
        }
        downloadSources.computeIfAbsent(profile, key -> new CopyOnWriteArrayList<>()).add(browser.downloads());
        io.vlinx.webview.permission.Permissions permissions = profilePermissions.get(profile);
        if (permissions != null) permissions.copyCallbacksTo(browser.permissions());
        io.vlinx.webview.zoom.ZoomLevels levels = profileZoomLevels.get(profile);
        if (levels != null) {
            if (!levels.defaultLevel().equals(io.vlinx.webview.zoom.ZoomLevel.P_100)) {
                browser.zoom().zoomLevels().defaultLevel(levels.defaultLevel());
            }
            levels.forward(browser.zoom().zoomLevels());
        }
    }

    /**
     * Sets the preferred color scheme ({@code prefers-color-scheme}) seen by all pages in this engine,
     * applying immediately to open browsers (waiting for acknowledgment from each) and to future browsers.
     * Corresponds to JxBrowser's {@code Engine.setTheme(Theme)}.
     *
     * @throws NullPointerException  if {@code theme} is {@code null}
     * @throws IllegalStateException if the engine is already closed
     */
    public void setTheme(Theme theme) {
        Objects.requireNonNull(theme, "theme");
        if (closed.get()) throw new IllegalStateException("Engine is already closed");
        this.theme = theme;
        for (Browser browser : List.copyOf(browsers)) {
            io.vlinx.webview.protocol.SyncWait.await(browser.theme(theme), () -> false, "set theme");
        }
    }

    /** Returns the color-scheme preference last set via {@link #setTheme}, or {@link Theme#SYSTEM} by default. */
    public Theme theme() {
        return theme;
    }

    /** Plugin service of the default profile (shorthand for {@code profiles().defaultProfile().plugins()}). */
    public io.vlinx.webview.plugin.Plugins plugins() {
        return profiles.defaultProfile().plugins();
    }

    /** Network service of the default profile (shorthand for {@code profiles().defaultProfile().network()}). */
    public io.vlinx.webview.net.Network network() {
        return profiles.defaultProfile().network();
    }

    /** Downloads service of the default profile (shorthand for {@code profiles().defaultProfile().downloads()}). */
    public io.vlinx.webview.download.Downloads downloads() {
        return profiles.defaultProfile().downloads();
    }

    /** Zoom levels of the default profile (shorthand for {@code profiles().defaultProfile().zoomLevels()}). */
    public io.vlinx.webview.zoom.ZoomLevels zoomLevels() {
        return profiles.defaultProfile().zoomLevels();
    }

    /** Permission callbacks of the default profile (shorthand for {@code profiles().defaultProfile().permissions()}). */
    public io.vlinx.webview.permission.Permissions permissions() {
        return profiles.defaultProfile().permissions();
    }

    /** Currently open browsers belonging to this engine. */
    public List<Browser> browsers() {
        return List.copyOf(browsers);
    }

    /** OS process ID of the native host process. */
    public long hostProcessId() {
        return process.pid();
    }

    /** Runtime directory for this engine (containing {@code host.log}, per-browser directories, and temporary cache if no {@code userDataDir} was specified). */
    public Path directory() {
        return directory;
    }

    void browserClosed(Browser browser) {
        browsers.remove(browser);
    }

    @Override
    public boolean isClosed() {
        return closed.get();
    }

    /**
     * Closes this engine: closes all open browsers, requests graceful host shutdown (forcibly terminating
     * the process if unresponsive), and cleans up temporary runtime files. May block for up to a few seconds;
     * do not call on a UI event thread.
     */
    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        for (Browser browser : List.copyOf(browsers)) {
            browser.close();
        }
        for (ProfileServices open : services.values()) {
            open.channel.close();
        }
        services.clear();
        try {
            channel.request(MessageType.ENGINE_SHUTDOWN, new byte[0]).get(2, TimeUnit.SECONDS);
        } catch (Exception ignored) {
            // Host already exited or did not respond in time; fall through to terminate the process below.
        }
        channel.close();
        try {
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                process.waitFor(2, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
        }
        release();
        fireClosed();
    }

    /**
     * Subscribes to engine lifecycle events ({@link io.vlinx.webview.engine.event.EngineCrashed} and
     * {@link io.vlinx.webview.engine.event.EngineClosed}). Subscriptions registered after the engine closes
     * will not receive events.
     */
    @Override
    public <E extends io.vlinx.webview.engine.event.EngineEvent> io.vlinx.webview.event.Subscription on(
            Class<E> eventClass, io.vlinx.webview.event.Observer<E> observer) {
        return subscriptions.register(eventClass, observer);
    }

    private record Crashed(Engine engine, int exitCode) implements io.vlinx.webview.engine.event.EngineCrashed { }

    private record Closed(Engine engine) implements io.vlinx.webview.engine.event.EngineClosed { }

    /** Invoked when the host process exits; if not initiated by {@link #close()}, dispatches {@code EngineCrashed} followed by {@code EngineClosed}. */
    private void hostExited() {
        if (!closed.compareAndSet(false, true)) return;
        int exitCode = process.exitValue();
        for (ProfileServices open : services.values()) {
            open.channel.close();
        }
        services.clear();
        channel.close();
        // Retain the runtime directory (host.log and per-browser diagnostics) on unexpected crashes for post-mortem debugging.
        if (claimedUserDataDir != null) Browser.releaseUserDataDir(claimedUserDataDir);
        executor.shutdownNow();
        System.err.println("[vlx-webview] Engine host process exited unexpectedly (exit code " + exitCode + "); host log retained at " + directory.resolve("host.log"));
        subscriptions.dispatch(new Crashed(this, exitCode));
        fireClosed();
    }

    private void fireClosed() {
        if (!closedFired.compareAndSet(false, true)) return;
        subscriptions.dispatch(new Closed(this));
        subscriptions.close();
    }

    /** Final cleanup after graceful engine shutdown: releases user-data lock, stops executor, and removes runtime directories once the process exits. */
    private void release() {
        if (claimedUserDataDir != null) Browser.releaseUserDataDir(claimedUserDataDir);
        executor.shutdownNow();
        if (!process.isAlive()) {
            for (Path deleted : deletedProfileDirectories) Browser.deleteRecursively(deleted);
            Browser.deleteRecursively(directory);
            if (!socketDirectory.equals(directory)) Browser.deleteRecursively(socketDirectory);
        }
    }
}
