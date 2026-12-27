package io.vlinx.webview.profile;

/**
 * A service belonging to a {@link Profile} (network, cookies, proxy, cache, permissions, downloads,
 * zoom, extensions, plugins, etc.). Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.profile.ProfileService}.
 */
public interface ProfileService {

    /**
     * Returns the profile that owns this service. Services obtained from an engine profile return
     * that profile; services obtained from a browser return the browser's profile, or {@code null}
     * for standalone {@code Browser.launch} instances started without an explicit profile.
     */
    Profile profile();
}
