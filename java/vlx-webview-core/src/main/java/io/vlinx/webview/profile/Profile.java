package io.vlinx.webview.profile;

import io.vlinx.webview.Browser;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A user profile storing cookies, cache, {@code localStorage}, passwords, and related state in a
 * single directory. Pass it to {@code BrowserOptions.profile(profile)} to launch a browser with it.
 *
 * <p>Profiles obtained from {@link io.vlinx.webview.Engine#profiles()} behave like JxBrowser
 * profiles: multiple browsers within the same engine process can share a profile concurrently.
 * Profiles obtained from {@link Profiles#at(java.nio.file.Path)} are intended for standalone
 * {@code Browser.launch} instances (one host process per browser); because Chromium does not allow
 * two processes to open the same profile directory concurrently, <b>a persistent standalone profile
 * can only be used by one instance at a time</b>. Incognito profiles are kept in memory only and
 * can be used by multiple instances simultaneously.
 */
public final class Profile {

    private final Profiles owner;
    private final String name;
    private final Path directory;
    private final boolean incognito;
    private final List<Browser> browsers = new CopyOnWriteArrayList<>();
    /** Profile ID inside the engine: 0 is the default profile; -1 means not yet created in the engine (or not an engine profile). */
    private volatile int hostId = -1;

    Profile(Profiles owner, String name, Path directory, boolean incognito) {
        this.owner = owner;
        this.name = Objects.requireNonNull(name);
        this.directory = directory;
        this.incognito = incognito;
    }

    public String name() {
        return name;
    }

    /** Returns the profile directory, or {@code null} for an incognito profile. */
    public Path directory() {
        return directory;
    }

    public boolean isIncognito() {
        return incognito;
    }

    /** Returns whether this is the {@link Profiles#defaultProfile()} instance. */
    public boolean isDefault() {
        return Profiles.DEFAULT_NAME.equals(name) && !incognito;
    }

    /** Returns the engine owning this profile, or {@code null} for profiles from {@link Profiles#at(java.nio.file.Path)}. */
    public io.vlinx.webview.Engine engine() {
        Profiles.Backend backend = owner.backend();
        return backend == null ? null : backend.engine();
    }

    /**
     * Opens a new browser using this profile. Engine profiles create a browser inside the engine
     * process; profiles from {@link Profiles#at(java.nio.file.Path)} launch a standalone instance
     * using the default host executable.
     *
     * @throws IllegalStateException if the engine is closed, the profile has been deleted, or the host fails to start
     */
    public Browser newBrowser() {
        Profiles.Backend backend = owner.backend();
        if (backend != null) return backend.newBrowser(this);
        try {
            return Browser.launch(io.vlinx.webview.BrowserOptions.builder()
                    .hostExecutable(io.vlinx.webview.BrowserOptions.defaultHostExecutable()).profile(this).build());
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Failed to launch browser instance: " + e.getMessage(), e);
        }
    }

    /**
     * Opens a new browser using the given rendering mode.
     *
     * @throws NullPointerException if {@code renderingMode} is {@code null}
     */
    public Browser newBrowser(io.vlinx.webview.RenderingMode renderingMode) {
        Objects.requireNonNull(renderingMode, "renderingMode");
        if (renderingMode == io.vlinx.webview.RenderingMode.OFF_SCREEN) return newBrowser();
        io.vlinx.webview.BrowserOptions.Builder options = io.vlinx.webview.BrowserOptions.builder()
                .renderingMode(renderingMode).profile(this);
        if (engine() != null) return engine().newBrowser(options.build());
        try {
            return Browser.launch(options.hostExecutable(io.vlinx.webview.BrowserOptions.defaultHostExecutable()).build());
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Failed to launch browser instance: " + e.getMessage(), e);
        }
    }

    /**
     * Returns the profile ID inside the engine, creating it on demand if necessary.
     * <b>For internal use</b> when an engine opens a browser.
     *
     * @throws IllegalStateException if this is not an engine profile or has been deleted
     */
    public synchronized int engineProfileId() {
        Profiles.Backend backend = owner.backend();
        if (backend == null) throw new IllegalStateException("Profile '" + name + "' does not belong to an engine");
        if (!owner.contains(this)) throw new IllegalStateException("Profile '" + name + "' has been deleted");
        if (hostId < 0) hostId = backend.newProfile(directory);
        return hostId;
    }

    synchronized void hostId(int id) {
        hostId = id;
    }

    int hostIdIfCreated() {
        return hostId;
    }

    /** Returns the browser instances currently using this profile. */
    public List<Browser> browsers() {
        return List.copyOf(browsers);
    }

    /** Returns preferences for this profile. Reading or writing preferences requires an active browser instance using this profile. */
    public ProfilePreferences preferences() {
        return new ProfilePreferences(this);
    }

    /**
     * Returns the HTTP authentication cache for this profile. Engine profiles do not require an open
     * browser; profiles from {@link Profiles#at(java.nio.file.Path)} delegate to the active instance.
     */
    public io.vlinx.webview.cache.HttpAuthCache httpAuthCache() {
        Profiles.Backend backend = owner.backend();
        return backend != null ? backend.httpAuthCache(this) : activeBrowser().httpAuthCache();
    }

    /**
     * Returns the cookie store shared by browsers on this profile. Engine profiles do not require an
     * open browser; profiles from {@link Profiles#at(java.nio.file.Path)} delegate to the active instance.
     */
    public io.vlinx.webview.net.CookieStore cookieStore() {
        Profiles.Backend backend = owner.backend();
        return backend != null ? backend.cookieStore(this) : activeBrowser().network().cookies();
    }

    /**
     * Returns stored address profiles for autofill, corresponding to JxBrowser's
     * {@code Profile.userDataProfiles()}. Engine profiles share this store across all browsers on
     * the profile without requiring an open browser; profiles from
     * {@link Profiles#at(java.nio.file.Path)} delegate to the active instance.
     */
    public io.vlinx.webview.user.UserDataProfiles userDataProfiles() {
        Profiles.Backend backend = owner.backend();
        return backend != null ? backend.userDataProfiles(this) : activeBrowser().userDataProfiles();
    }

    /**
     * Returns extensions installed on this profile, corresponding to JxBrowser's
     * {@code Profile.extensions()}. Engine profiles apply installed extensions across all browsers
     * on the profile without requiring an open browser; profiles from
     * {@link Profiles#at(java.nio.file.Path)} delegate to the active instance.
     */
    public io.vlinx.webview.extensions.Extensions extensions() {
        Profiles.Backend backend = owner.backend();
        return backend != null ? backend.extensions(this) : activeBrowser().extensions();
    }

    /**
     * Returns the plugins service (such as built-in PDF viewer configuration), corresponding to
     * JxBrowser's {@code Profile.plugins()}. Available on engine profiles without opening a browser.
     *
     * @throws UnsupportedOperationException for profiles from {@link Profiles#at(java.nio.file.Path)} (use {@code browser.pdfViewer()})
     */
    public io.vlinx.webview.plugin.Plugins plugins() {
        Profiles.Backend backend = owner.backend();
        if (backend == null) throw new UnsupportedOperationException("Plugins service is only available on engine profiles; use browser.pdfViewer() for standalone instances");
        return backend.plugins(this);
    }

    /**
     * Returns stored credit cards for autofill, corresponding to JxBrowser's
     * {@code Profile.creditCards()}. Engine profiles share this store across all browsers on the
     * profile without requiring an open browser; profiles from
     * {@link Profiles#at(java.nio.file.Path)} delegate to the active instance.
     */
    public io.vlinx.webview.card.CreditCards creditCards() {
        Profiles.Backend backend = owner.backend();
        return backend != null ? backend.creditCards(this) : activeBrowser().creditCards();
    }

    /**
     * Returns the password store shared across browsers on this profile, corresponding to
     * JxBrowser's {@code Profile.passwordStore()}. Engine profiles use the profile's own service
     * channel even when no browser is open; profiles from {@link Profiles#at(java.nio.file.Path)}
     * delegate to the active instance.
     *
     * @throws IllegalStateException if no browser instance is open on a {@link Profiles#at(java.nio.file.Path)} profile
     */
    public io.vlinx.webview.password.PasswordStore passwordStore() {
        Profiles.Backend backend = owner.backend();
        return backend != null ? backend.passwordStore(this) : activeBrowser().passwordStore();
    }

    /**
     * Returns the network service for this profile, corresponding to JxBrowser's
     * {@code Profile.network()}. On engine profiles, network callbacks and event listeners apply to
     * all current and future browsers on the profile, and cookies and proxy settings work without
     * opening a browser. On {@link Profiles#at(java.nio.file.Path)} profiles, delegates to the active instance.
     */
    public io.vlinx.webview.net.Network network() {
        Profiles.Backend backend = owner.backend();
        return backend != null ? backend.network(this) : activeBrowser().network();
    }

    /**
     * Returns downloads for this profile, corresponding to JxBrowser's {@code Profile.downloads()}.
     * On engine profiles, {@code list()} aggregates downloads across all browsers opened on this
     * profile during the current engine session (including closed ones), without requiring an open
     * browser. On {@link Profiles#at(java.nio.file.Path)} profiles, delegates to the active instance.
     *
     * <p><b>Difference from JxBrowser:</b> includes only downloads from the current engine run,
     * excluding earlier records from Chromium's persistent download history.
     */
    public io.vlinx.webview.download.Downloads downloads() {
        Profiles.Backend backend = owner.backend();
        return backend != null ? backend.downloads(this) : activeBrowser().downloads();
    }

    /**
     * Returns the proxy configuration shared by browsers on this profile. Engine profiles do not
     * require an open browser; profiles from {@link Profiles#at(java.nio.file.Path)} delegate to
     * the active instance.
     */
    public io.vlinx.webview.net.proxy.Proxy proxy() {
        Profiles.Backend backend = owner.backend();
        return backend != null ? backend.proxy(this) : activeBrowser().network().proxy();
    }

    /**
     * Returns the HTTP cache for this profile. Engine profiles do not require an open browser;
     * profiles from {@link Profiles#at(java.nio.file.Path)} delegate to the active instance.
     */
    public io.vlinx.webview.cache.HttpCache httpCache() {
        Profiles.Backend backend = owner.backend();
        return backend != null ? backend.httpCache(this) : activeBrowser().httpCache();
    }

    /**
     * Returns permission management for this profile, corresponding to JxBrowser's
     * {@code Profile.permissions()}. On engine profiles, callbacks registered here apply to all
     * current and future browsers on the profile without opening a browser first. On
     * {@link Profiles#at(java.nio.file.Path)} profiles, delegates to the active instance and must
     * be re-registered on subsequent instances after closing.
     */
    public io.vlinx.webview.permission.Permissions permissions() {
        Profiles.Backend backend = owner.backend();
        return backend != null ? backend.permissions(this) : activeBrowser().permissions();
    }

    /**
     * Returns default zoom levels and zoom change notifications for this profile, corresponding to
     * JxBrowser's {@code Profile.zoomLevels()}. On engine profiles, the default level applies to
     * all current and future browsers on the profile and zoom changes from any of them are reported,
     * without opening a browser first. On {@link Profiles#at(java.nio.file.Path)} profiles,
     * delegates to the active instance.
     */
    public io.vlinx.webview.zoom.ZoomLevels zoomLevels() {
        Profiles.Backend backend = owner.backend();
        return backend != null ? backend.zoomLevels(this) : activeBrowser().zoom().zoomLevels();
    }

    /** Returns media casting, delegated to the active browser instance using this profile. */
    public io.vlinx.webview.cast.MediaCasting mediaCasting() {
        return activeBrowser().mediaCasting();
    }

    /** Returns the active browser instance currently using this profile. */
    Browser activeBrowser() {
        if (browsers.isEmpty()) {
            throw new IllegalStateException("Profile '" + name + "' has no active browser instance; preferences and caches cannot be accessed");
        }
        return browsers.get(0);
    }

    /** Registers a browser instance as using this profile. <b>For internal use</b> by {@code Browser.launch}. */
    public void attach(Browser browser) {
        browsers.add(browser);
    }

    /** Unregisters a browser instance from this profile. <b>For internal use</b> by {@code Browser.close}. */
    public void detach(Browser browser) {
        browsers.remove(browser);
    }

    Profiles owner() {
        return owner;
    }

    @Override
    public String toString() {
        return incognito ? "Incognito profile " + name : "Profile " + name + " @ " + directory;
    }
}
