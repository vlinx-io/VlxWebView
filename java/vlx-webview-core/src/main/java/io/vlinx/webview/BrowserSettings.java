package io.vlinx.webview;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Browser settings controlling JavaScript execution, image loading, background color, and font families.
 * Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.browser.BrowserSettings}.
 *
 * <pre>{@code
 * Browser browser = Browser.launch(BrowserOptions.builder()
 *         .url("https://example.com")
 *         .settings(BrowserSettings.builder()
 *                 .imagesEnabled(false)
 *                 .backgroundColor(0xFF202030)
 *                 .standardFont("Courier New")
 *                 .build())
 *         .build());
 * }</pre>
 *
 * <h2>Launch-Time Configuration vs. Live Runtime Values</h2>
 *
 * <p>An instance constructed via {@link #builder()} represents <b>launch-time configuration</b> passed
 * to {@code BrowserOptions} and handed to {@code CefBrowserHost::CreateBrowser} once during creation;
 * unset fields retain the engine's built-in defaults. Because CEF reapplies these initial browser
 * settings whenever web preferences refresh, settings locked down at launch cannot be relaxed later.
 *
 * <p>The instance returned by {@link Browser#settings()} is bound to a live {@link Browser}, exposing
 * JxBrowser-compatible getters and mutators for <b>current runtime values</b>: JavaScript, images,
 * plugins, font sizes, font families, and WebRTC IP handling policy update Chromium preferences, while
 * background color, scrollbar visibility, and script cookie access use Chrome DevTools Protocol overrides.
 * Calling live mutators or getters on an unbound {@link #builder()} instance throws
 * {@link IllegalStateException}.
 *
 * <p>Settings that cannot be modified at runtime include clipboard access permissions and default character
 * encoding (calling their mutators throws {@link UnsupportedOperationException}), as well as overscroll
 * history navigation. Local storage and script-initiated window closing can be toggled live, except that
 * local storage disabled at launch cannot be re-enabled and script window closing allowed at launch cannot
 * be revoked.
 */
public final class BrowserSettings {

    private static final BrowserSettings DEFAULTS = builder().build();

    private final Boolean javaScriptEnabled;
    private final Boolean imagesEnabled;
    private final Boolean localStorageEnabled;
    private final Boolean scriptsCanCloseWindows;
    private final Boolean javaScriptCanAccessClipboard;
    private final Boolean remoteFontsEnabled;
    private final Boolean webGlEnabled;
    private final Boolean textAreasResizable;
    private final Boolean tabToLinks;
    private final Integer backgroundColor;
    private final String standardFont;
    private final String serifFont;
    private final String sansSerifFont;
    private final String fixedWidthFont;
    private final String cursiveFont;
    private final String fantasyFont;
    private final boolean scrollbarsHidden;
    private final boolean allowRunningInsecureContent;
    private final boolean overscrollHistoryNavigationEnabled;

    /** Non-null when obtained from {@link Browser#settings()} (bound to a live browser); {@code null} for launch-time configurations. */
    private final Browser browser;
    private volatile io.vlinx.webview.ui.Color liveBackground;
    private volatile boolean liveScrollbarsHidden;
    private volatile boolean liveCookiesFromScript = true;
    private volatile boolean liveLocalStorage = true;
    private volatile boolean liveScriptsCloseWindows;

    /** Binds a live settings view to {@code browser}, seeded from its launch configuration. <b>Internal use only</b>, called by {@code Browser}. */
    BrowserSettings(BrowserSettings launch, Browser browser) {
        this.browser = java.util.Objects.requireNonNull(browser, "browser");
        this.javaScriptEnabled = launch.javaScriptEnabled;
        this.imagesEnabled = launch.imagesEnabled;
        this.localStorageEnabled = launch.localStorageEnabled;
        this.liveLocalStorage = !Boolean.FALSE.equals(launch.localStorageEnabled);
        this.liveScriptsCloseWindows = Boolean.TRUE.equals(launch.scriptsCanCloseWindows);
        this.scriptsCanCloseWindows = launch.scriptsCanCloseWindows;
        this.javaScriptCanAccessClipboard = launch.javaScriptCanAccessClipboard;
        this.remoteFontsEnabled = launch.remoteFontsEnabled;
        this.webGlEnabled = launch.webGlEnabled;
        this.textAreasResizable = launch.textAreasResizable;
        this.tabToLinks = launch.tabToLinks;
        this.backgroundColor = launch.backgroundColor;
        this.standardFont = launch.standardFont;
        this.serifFont = launch.serifFont;
        this.sansSerifFont = launch.sansSerifFont;
        this.fixedWidthFont = launch.fixedWidthFont;
        this.cursiveFont = launch.cursiveFont;
        this.fantasyFont = launch.fantasyFont;
        this.scrollbarsHidden = launch.scrollbarsHidden;
        this.allowRunningInsecureContent = launch.allowRunningInsecureContent;
        this.overscrollHistoryNavigationEnabled = launch.overscrollHistoryNavigationEnabled;
        this.liveBackground = io.vlinx.webview.ui.Color.ofArgb(launch.backgroundColor == null ? 0xFFFFFFFF : launch.backgroundColor);
        this.liveScrollbarsHidden = launch.scrollbarsHidden;
    }

    private BrowserSettings(Builder builder) {
        this.browser = null;
        this.javaScriptEnabled = builder.javaScriptEnabled;
        this.imagesEnabled = builder.imagesEnabled;
        this.localStorageEnabled = builder.localStorageEnabled;
        this.scriptsCanCloseWindows = builder.scriptsCanCloseWindows;
        this.javaScriptCanAccessClipboard = builder.javaScriptCanAccessClipboard;
        this.remoteFontsEnabled = builder.remoteFontsEnabled;
        this.webGlEnabled = builder.webGlEnabled;
        this.textAreasResizable = builder.textAreasResizable;
        this.tabToLinks = builder.tabToLinks;
        this.backgroundColor = builder.backgroundColor;
        this.standardFont = builder.standardFont;
        this.serifFont = builder.serifFont;
        this.sansSerifFont = builder.sansSerifFont;
        this.fixedWidthFont = builder.fixedWidthFont;
        this.cursiveFont = builder.cursiveFont;
        this.fantasyFont = builder.fantasyFont;
        this.scrollbarsHidden = builder.scrollbarsHidden;
        this.allowRunningInsecureContent = builder.allowRunningInsecureContent;
        this.overscrollHistoryNavigationEnabled = builder.overscrollHistoryNavigationEnabled;
    }

    /** Returns an empty launch configuration that leaves every setting at the engine default. */
    public static BrowserSettings defaults() {
        return DEFAULTS;
    }

    public static Builder builder() {
        return new Builder();
    }

    /**
     * Lists installed system font families, deduplicated and sorted by family name, suitable for
     * configuring {@code standardFont} and related font properties.
     *
     * <p>CEF does not expose a font enumeration API; this queries Java's {@code GraphicsEnvironment},
     * which reflects the same OS font catalog available to Chromium. Display names use the default locale.
     */
    public java.util.List<io.vlinx.webview.ui.Font> fontList() {
        return systemFonts();
    }

    static java.util.List<io.vlinx.webview.ui.Font> systemFonts() {
        java.util.Map<String, io.vlinx.webview.ui.Font> fonts = new java.util.TreeMap<>();
        for (java.awt.Font font : java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().getAllFonts()) {
            String family = font.getFamily(java.util.Locale.ROOT);
            fonts.putIfAbsent(family, new io.vlinx.webview.ui.Font(family, font.getFamily()));
        }
        return java.util.List.copyOf(fonts.values());
    }

    /** Launch-time JavaScript setting, or {@code null} to keep the engine default (enabled). */
    public Boolean javaScriptEnabled() {
        return javaScriptEnabled;
    }

    /** Launch-time automatic image loading setting, or {@code null} for the engine default. */
    public Boolean imagesEnabled() {
        return imagesEnabled;
    }

    /** Launch-time {@code window.localStorage} setting; when disabled, page access throws an exception or returns {@code null}. */
    public Boolean localStorageEnabled() {
        return localStorageEnabled;
    }

    /** Launch-time setting controlling whether scripts may close windows not opened by script via {@code window.close()}. */
    public Boolean scriptsCanCloseWindows() {
        return scriptsCanCloseWindows;
    }

    /** Launch-time setting controlling whether scripts may access the system clipboard without user gesture. */
    public Boolean javaScriptCanAccessClipboard() {
        return javaScriptCanAccessClipboard;
    }

    /** Launch-time setting controlling whether remote web fonts ({@code @font-face}) are loaded. */
    public Boolean remoteFontsEnabled() {
        return remoteFontsEnabled;
    }

    /** Launch-time WebGL setting. <b>Can only disable WebGL, not force-enable it</b>; see {@link Builder#webGlEnabled}. */
    public Boolean webGlEnabled() {
        return webGlEnabled;
    }

    /** Launch-time setting controlling whether {@code <textarea>} elements are user-resizable. */
    public Boolean textAreasResizable() {
        return textAreasResizable;
    }

    /** Launch-time setting controlling whether Tab traversal visits links. */
    public Boolean tabToLinks() {
        return tabToLinks;
    }

    /** Launch-time background color ({@code 0xAARRGGBB}), or {@code null} for the default opaque white. */
    public Integer backgroundColor() {
        return backgroundColor;
    }

    public String standardFontFamily() {
        return standardFont;
    }

    public String serifFontFamily() {
        return serifFont;
    }

    public String sansSerifFontFamily() {
        return sansSerifFont;
    }

    public String fixedWidthFontFamily() {
        return fixedWidthFont;
    }

    public String cursiveFont() {
        return cursiveFont;
    }

    public String fantasyFont() {
        return fantasyFont;
    }

    /** Returns whether scrollbars are hidden. */
    public boolean scrollbarsHidden() {
        if (browser != null) return liveScrollbarsHidden;
        return scrollbarsHidden;
    }

    /**
     * Returns whether insecure HTTP active subresources (scripts, stylesheets) are allowed on HTTPS pages
     * (mixed content; disallowed by default). Reads the live preference when bound to {@code browser.settings()},
     * or the launch configuration otherwise.
     */
    public boolean isAllowRunningInsecureContent() {
        if (browser == null) return allowRunningInsecureContent;
        return allowRunningInsecureContent || "true".equals(pref("webkit.webprefs.allow_running_insecure_content"));
    }

    /** Allows loading HTTP active subresources inside HTTPS pages, taking effect on the next load. */
    public void allowRunningInsecureContent() {
        pref("webkit.webprefs.allow_running_insecure_content", "true");
    }

    /**
     * Disallows loading HTTP active subresources inside HTTPS pages, taking effect on the next load.
     *
     * @throws UnsupportedOperationException if insecure content was enabled at launch via
     *                                       {@link Builder#allowRunningInsecureContent(boolean)}, which sets a startup flag that cannot be revoked
     */
    public void disallowRunningInsecureContent() {
        live();
        if (allowRunningInsecureContent) {
            throw new UnsupportedOperationException("allowed at launch with Builder.allowRunningInsecureContent(true); cannot be revoked while running");
        }
        pref("webkit.webprefs.allow_running_insecure_content", "false");
    }

    /** Returns whether horizontal overscroll triggers back/forward history navigation (enabled by default). */
    public boolean overscrollHistoryNavigationEnabled() {
        return overscrollHistoryNavigationEnabled;
    }

    /** Returns {@code true} if the launch background color has an alpha channel of {@code 0} ({@code false} when unset). */
    public boolean isTransparentBackground() {
        return backgroundColor != null && ((backgroundColor >>> 24) & 0xFF) == 0;
    }

    /**
     * Encodes non-default settings into the {@code --vlx-settings} host command-line value (internal wire format).
     *
     * <p>Produces semicolon-separated {@code key=value} pairs (e.g., {@code js=0;font-standard=Courier New})
     * with {@code %} and {@code ;} escaped as {@code %25} and {@code %3B}, matching {@code browser_settings_spec.cc}.
     */
    public String encode() {
        Map<String, String> pairs = new LinkedHashMap<>();
        put(pairs, "js", javaScriptEnabled);
        put(pairs, "images", imagesEnabled);
        put(pairs, "localstorage", localStorageEnabled);
        put(pairs, "closewindows", scriptsCanCloseWindows);
        put(pairs, "clipboard", javaScriptCanAccessClipboard);
        put(pairs, "remotefonts", remoteFontsEnabled);
        // Only propagate an explicit "off" value for WebGL; see Builder.webGlEnabled.
        if (Boolean.FALSE.equals(webGlEnabled)) {
            pairs.put("webgl", "0");
        }
        put(pairs, "textarearesize", textAreasResizable);
        put(pairs, "tabtolinks", tabToLinks);
        if (backgroundColor != null) {
            pairs.put("bgcolor", Long.toString(backgroundColor & 0xFFFFFFFFL));
        }
        putText(pairs, "font-standard", standardFont);
        putText(pairs, "font-serif", serifFont);
        putText(pairs, "font-sansserif", sansSerifFont);
        putText(pairs, "font-fixed", fixedWidthFont);
        putText(pairs, "font-cursive", cursiveFont);
        putText(pairs, "font-fantasy", fantasyFont);
        if (scrollbarsHidden) {
            pairs.put("hidescrollbars", "1");
        }
        if (allowRunningInsecureContent) {
            pairs.put("insecurecontent", "1");
        }
        if (!overscrollHistoryNavigationEnabled) {
            pairs.put("no-overscroll-nav", "1");
        }

        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : pairs.entrySet()) {
            if (sb.length() > 0) {
                sb.append(';');
            }
            sb.append(entry.getKey()).append('=').append(escape(entry.getValue()));
        }
        return sb.toString();
    }

    // ------------------------------------------------------------ Live values (JxBrowser-compatible API)
    //
    // Available only on the instance returned by browser.settings(). Runtime-mutable settings take one
    // of two paths: Chromium preferences (webkit.webprefs.*, intl.charset_default, default content settings),
    // or Chrome DevTools Protocol Emulation overrides (background color, scrollbar visibility, document.cookie)
    // that persist for the browser's lifetime. Settings fixed in BrowserOptions at launch take precedence in CEF.

    private Browser live() {
        if (browser == null) {
            throw new IllegalStateException("Live settings can only be read or modified on an instance obtained from browser.settings()");
        }
        return browser;
    }

    private String pref(String name) {
        Browser owner = live();
        return owner.network().awaitInternal(owner.network().preferenceValue(name), "preference " + name);
    }

    private void pref(String name, String value) {
        Browser owner = live();
        owner.network().awaitInternal(owner.network().preferenceValue(name, value), "preference " + name);
    }

    private void devTools(String method, String params) {
        Browser owner = live();
        owner.network().awaitInternal(owner.devToolsCall(method, params), method);
    }

    /** Returns the {@link Browser} that owns these live settings. */
    public Browser browser() {
        return live();
    }

    /** Default character encoding used when a page omits a charset declaration (e.g., {@code "windows-1252"}). */
    public String defaultEncoding() {
        return pref("intl.charset_default");
    }

    /**
     * Unsupported at runtime because Chromium auto-detects encoding for pages without an explicit charset,
     * ignoring runtime changes to this preference.
     *
     * @throws UnsupportedOperationException always
     */
    public void defaultEncoding(String encoding) {
        java.util.Objects.requireNonNull(encoding, "encoding");
        live();
        throw new UnsupportedOperationException("Default encoding cannot be changed at runtime; Chromium auto-detects encoding for pages without a declared charset");
    }

    /** Default backdrop color visible when the page does not paint its own background. */
    public io.vlinx.webview.ui.Color defaultBackgroundColor() {
        live();
        return liveBackground;
    }

    /** Updates the page's default background color immediately. An alpha of {@code 0} enables a transparent background. */
    public void defaultBackgroundColor(io.vlinx.webview.ui.Color color) {
        java.util.Objects.requireNonNull(color, "color");
        devTools("Emulation.setDefaultBackgroundColorOverride", "{\"color\":{\"r\":" + Math.round(color.red() * 255)
                + ",\"g\":" + Math.round(color.green() * 255) + ",\"b\":" + Math.round(color.blue() * 255)
                + ",\"a\":" + color.alpha() + "}}");
        liveBackground = color;
    }

    public boolean isJavaScriptEnabled() {
        return !Boolean.FALSE.equals(javaScriptEnabled) && "true".equals(pref("webkit.webprefs.javascript_enabled"));
    }

    /** Enables JavaScript execution, taking effect on the next page load. */
    public void enableJavaScript() {
        pref("webkit.webprefs.javascript_enabled", "true");
    }

    /** Disables JavaScript execution, taking effect on the next page load. */
    public void disableJavaScript() {
        pref("webkit.webprefs.javascript_enabled", "false");
    }

    /** Returns whether images are automatically downloaded from the network. */
    public boolean isAllowLoadingImagesAutomatically() {
        return !Boolean.FALSE.equals(imagesEnabled) && "true".equals(pref("webkit.webprefs.loads_images_automatically"));
    }

    public void allowLoadingImagesAutomatically() {
        pref("webkit.webprefs.loads_images_automatically", "true");
    }

    /** Stops automatically downloading images, taking effect on the next page load. */
    public void disallowLoadingImagesAutomatically() {
        pref("webkit.webprefs.loads_images_automatically", "false");
    }

    /** Returns whether images are rendered, backed by Chromium's default content settings. */
    public boolean isImagesEnabled() {
        return !"2".equals(pref("profile.default_content_setting_values.images"));
    }

    public void enableImages() {
        pref("profile.default_content_setting_values.images", "1");
    }

    /** Disables image rendering, taking effect on the next page load. */
    public void disableImages() {
        pref("profile.default_content_setting_values.images", "2");
    }

    /** Returns whether built-in plugins (such as the PDF viewer) are enabled. */
    public boolean isPluginsEnabled() {
        return "true".equals(pref("webkit.webprefs.plugins_enabled"));
    }

    public void enablePlugins() {
        pref("webkit.webprefs.plugins_enabled", "true");
    }

    /** Disables built-in plugins on the next page load ({@code navigator.plugins} becomes empty and PDFs are not rendered inline). */
    public void disablePlugins() {
        pref("webkit.webprefs.plugins_enabled", "false");
    }

    /**
     * Returns whether scripts may access the clipboard without a user gesture (e.g., {@code document.execCommand('copy')}).
     * Reflects the launch-time configuration (disabled by default).
     */
    public boolean isAllowJavaScriptAccessClipboard() {
        live();
        return Boolean.TRUE.equals(javaScriptCanAccessClipboard);
    }

    /**
     * Cannot be modified at runtime because Chromium does not synchronize this preference dynamically;
     * configure via {@link Builder#javaScriptCanAccessClipboard(boolean)} before launch.
     *
     * @throws UnsupportedOperationException always
     */
    public void allowJavaScriptAccessClipboard() {
        live();
        throw new UnsupportedOperationException("Clipboard access permission cannot be changed at runtime; configure it via BrowserSettings.builder() before launch");
    }

    /** See {@link #allowJavaScriptAccessClipboard()}. */
    public void disallowJavaScriptAccessClipboard() {
        live();
        throw new UnsupportedOperationException("Clipboard access permission cannot be changed at runtime; configure it via BrowserSettings.builder() before launch");
    }

    /** Hides scrollbars while keeping the page scrollable, taking effect on the next page load. */
    public void hideScrollbars() {
        devTools("Emulation.setScrollbarsHidden", "{\"hidden\":true}");
        liveScrollbarsHidden = true;
    }

    /** Shows scrollbars, taking effect on the next page load. */
    public void showScrollbars() {
        devTools("Emulation.setScrollbarsHidden", "{\"hidden\":false}");
        liveScrollbarsHidden = false;
    }

    /** Returns whether {@code window.localStorage} is enabled (when disabled, pages read {@code null}). */
    public boolean isLocalStorageEnabled() {
        live();
        return liveLocalStorage;
    }

    /**
     * Enables local storage, taking effect immediately on the current main-frame document and on subsequent loads.
     *
     * @throws UnsupportedOperationException if local storage was disabled at launch via {@link Builder#localStorageEnabled(boolean)}
     */
    public void enableLocalStorage() {
        Browser owner = live();
        if (Boolean.FALSE.equals(localStorageEnabled)) {
            throw new UnsupportedOperationException("disabled at launch with Builder.localStorageEnabled(false); cannot be enabled while running");
        }
        liveLocalStorage = true;
        owner.localStorageDisabled(false);
    }

    /** Disables local storage so {@code window.localStorage} evaluates to {@code null} immediately in the main frame and on future loads. */
    public void disableLocalStorage() {
        Browser owner = live();
        liveLocalStorage = false;
        if (!Boolean.FALSE.equals(localStorageEnabled)) owner.localStorageDisabled(true);
    }

    /** Returns whether page scripts may call {@code window.close()} to close windows not opened by script (such as this browser). */
    public boolean isAllowScriptsToCloseWindows() {
        live();
        return liveScriptsCloseWindows;
    }

    /** Allows page scripts to close this browser via {@code window.close()} (dispatching {@code BrowserClosed}). */
    public void allowScriptsToCloseWindows() {
        Browser owner = live();
        liveScriptsCloseWindows = true;
        if (!Boolean.TRUE.equals(scriptsCanCloseWindows)) owner.scriptsCloseWindowsAllowed(true);
    }

    /**
     * Revokes permission for scripts to close windows not opened by script.
     *
     * @throws UnsupportedOperationException if script window closing was enabled at launch via {@link Builder#scriptsCanCloseWindows(boolean)}
     */
    public void disallowScriptsToCloseWindows() {
        Browser owner = live();
        if (Boolean.TRUE.equals(scriptsCanCloseWindows)) {
            throw new UnsupportedOperationException("allowed at launch with Builder.scriptsCanCloseWindows(true); cannot be revoked while running");
        }
        liveScriptsCloseWindows = false;
        owner.scriptsCloseWindowsAllowed(false);
    }

    /** Returns whether page scripts can read and write {@code document.cookie} (HTTP requests still carry cookies regardless). */
    public boolean isAllowJavaScriptAccessCookies() {
        live();
        return liveCookiesFromScript;
    }

    public void allowJavaScriptAccessCookies() {
        devTools("Emulation.setDocumentCookieDisabled", "{\"disabled\":false}");
        liveCookiesFromScript = true;
    }

    /** Blocks script access to {@code document.cookie} immediately (reads return an empty string and writes are ignored). */
    public void disallowJavaScriptAccessCookies() {
        devTools("Emulation.setDocumentCookieDisabled", "{\"disabled\":true}");
        liveCookiesFromScript = false;
    }

    /** Enables a transparent page background by setting the default background color to fully transparent. */
    public void enableTransparentBackground() {
        defaultBackgroundColor(io.vlinx.webview.ui.Color.rgba(0f, 0f, 0f, 0f));
    }

    /** Disables transparency and restores an opaque white default background color. */
    public void disableTransparentBackground() {
        defaultBackgroundColor(io.vlinx.webview.ui.Color.rgb(1f, 1f, 1f));
    }

    public boolean isTransparentBackgroundEnabled() {
        return defaultBackgroundColor().alpha() == 0f;
    }

    /** Default font size in pixels for text without an explicit CSS font size. */
    public io.vlinx.webview.ui.FontSizeInPixels defaultFontSize() {
        return io.vlinx.webview.ui.FontSizeInPixels.of(Integer.parseInt(pref("webkit.webprefs.default_font_size")));
    }

    /** Updates the default font size, reflowing already-loaded pages immediately. */
    public void defaultFontSize(io.vlinx.webview.ui.FontSizeInPixels size) {
        java.util.Objects.requireNonNull(size, "size");
        pref("webkit.webprefs.default_font_size", Integer.toString(size.value()));
    }

    private io.vlinx.webview.ui.Font font(String family) {
        String name = pref("webkit.webprefs.fonts." + family + ".Zyyy");
        for (io.vlinx.webview.ui.Font font : systemFonts()) {
            if (font.fontName().equals(name)) return font;
        }
        return new io.vlinx.webview.ui.Font(name, name);
    }

    private void font(String family, io.vlinx.webview.ui.Font font) {
        java.util.Objects.requireNonNull(font, "font");
        pref("webkit.webprefs.fonts." + family + ".Zyyy", font.fontName());
    }

    /** Fallback font used when CSS omits {@code font-family} or names an unavailable family. */
    public io.vlinx.webview.ui.Font standardFont() { return font("standard"); }
    public void standardFont(io.vlinx.webview.ui.Font font) { font("standard", font); }
    /** Font used for {@code font-family: serif}. */
    public io.vlinx.webview.ui.Font serifFont() { return font("serif"); }
    public void serifFont(io.vlinx.webview.ui.Font font) { font("serif", font); }
    /** Font used for {@code font-family: sans-serif}. */
    public io.vlinx.webview.ui.Font sansSerifFont() { return font("sansserif"); }
    public void sansSerifFont(io.vlinx.webview.ui.Font font) { font("sansserif", font); }
    /** Font used for {@code font-family: monospace}. */
    public io.vlinx.webview.ui.Font fixedWidthFont() { return font("fixed"); }
    public void fixedWidthFont(io.vlinx.webview.ui.Font font) { font("fixed", font); }
    /** Font used for {@code font-family: math} and MathML rendering. */
    public io.vlinx.webview.ui.Font mathematicalFont() { return font("math"); }
    public void mathematicalFont(io.vlinx.webview.ui.Font font) { font("math", font); }

    /** Returns the active WebRTC local IP exposure policy. */
    public WebRtcIpHandlingPolicy webRtcIpHandlingPolicy() {
        return WebRtcIpHandlingPolicy.of(pref("webrtc.ip_handling_policy"));
    }

    /** Updates the WebRTC IP handling policy for newly established peer connections. */
    public void webRtcIpHandlingPolicy(WebRtcIpHandlingPolicy policy) {
        java.util.Objects.requireNonNull(policy, "policy");
        pref("webrtc.ip_handling_policy", policy.value());
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof BrowserSettings settings && encode().equals(settings.encode());
    }

    @Override
    public int hashCode() {
        return encode().hashCode();
    }

    @Override
    public String toString() {
        String encoded = encode();
        return encoded.isEmpty() ? "BrowserSettings[defaults]" : "BrowserSettings[" + encoded + "]";
    }

    private static void put(Map<String, String> pairs, String key, Boolean value) {
        if (value != null) {
            pairs.put(key, value ? "1" : "0");
        }
    }

    private static void putText(Map<String, String> pairs, String key, String value) {
        if (value != null && !value.isEmpty()) {
            pairs.put(key, value);
        }
    }

    private static String escape(String value) {
        return value.replace("%", "%25").replace(";", "%3B");
    }

    /** Builder for launch-time {@link BrowserSettings}. Unset fields keep the engine's defaults. */
    public static final class Builder {

        private Boolean javaScriptEnabled;
        private Boolean imagesEnabled;
        private Boolean localStorageEnabled;
        private Boolean scriptsCanCloseWindows;
        private Boolean javaScriptCanAccessClipboard;
        private Boolean remoteFontsEnabled;
        private Boolean webGlEnabled;
        private Boolean textAreasResizable;
        private Boolean tabToLinks;
        private Integer backgroundColor;
        private String standardFont;
        private String serifFont;
        private String sansSerifFont;
        private String fixedWidthFont;
        private String cursiveFont;
        private String fantasyFont;
        private boolean scrollbarsHidden;
        private boolean allowRunningInsecureContent;
        private boolean overscrollHistoryNavigationEnabled = true;

        public Builder javaScriptEnabled(boolean enabled) {
            this.javaScriptEnabled = enabled;
            return this;
        }

        public Builder imagesEnabled(boolean enabled) {
            this.imagesEnabled = enabled;
            return this;
        }

        public Builder localStorageEnabled(boolean enabled) {
            this.localStorageEnabled = enabled;
            return this;
        }

        public Builder scriptsCanCloseWindows(boolean allowed) {
            this.scriptsCanCloseWindows = allowed;
            return this;
        }

        public Builder javaScriptCanAccessClipboard(boolean allowed) {
            this.javaScriptCanAccessClipboard = allowed;
            return this;
        }

        public Builder remoteFontsEnabled(boolean enabled) {
            this.remoteFontsEnabled = enabled;
            return this;
        }

        /**
         * Enables or disables WebGL.
         *
         * <p><b>Passing {@code true} leaves WebGL at the engine default rather than force-enabling it.</b>
         * As noted in CEF's {@code renderer_prefs.cc} ("Never explicitly enable GPU-related functions in
         * this method because the GPU blacklist is not being checked here"), force-enabling here would
         * bypass the GPU blocklist, so only {@code false} is forwarded to explicitly disable WebGL.
         */
        public Builder webGlEnabled(boolean enabled) {
            this.webGlEnabled = enabled;
            return this;
        }

        public Builder textAreasResizable(boolean resizable) {
            this.textAreasResizable = resizable;
            return this;
        }

        public Builder tabToLinks(boolean enabled) {
            this.tabToLinks = enabled;
            return this;
        }

        /** Sets the initial background color ({@code 0xAARRGGBB}). An alpha of {@code 0} enables transparency. */
        public Builder backgroundColor(int argb) {
            this.backgroundColor = argb;
            return this;
        }

        /** Enables a transparent background (equivalent to setting background color alpha to {@code 0}). */
        public Builder transparentBackground() {
            return backgroundColor(0);
        }

        public Builder standardFont(String font) {
            this.standardFont = font;
            return this;
        }

        public Builder serifFont(String font) {
            this.serifFont = font;
            return this;
        }

        public Builder sansSerifFont(String font) {
            this.sansSerifFont = font;
            return this;
        }

        public Builder fixedWidthFont(String font) {
            this.fixedWidthFont = font;
            return this;
        }

        public Builder cursiveFont(String font) {
            this.cursiveFont = font;
            return this;
        }

        public Builder fantasyFont(String font) {
            this.fantasyFont = font;
            return this;
        }

        public Builder scrollbarsHidden(boolean hidden) {
            this.scrollbarsHidden = hidden;
            return this;
        }

        public Builder allowRunningInsecureContent(boolean allowed) {
            this.allowRunningInsecureContent = allowed;
            return this;
        }

        public Builder overscrollHistoryNavigationEnabled(boolean enabled) {
            this.overscrollHistoryNavigationEnabled = enabled;
            return this;
        }

        public BrowserSettings build() {
            return new BrowserSettings(this);
        }
    }
}
