package io.vlinx.webview.plugin;

/**
 * Profile-scoped plugin service, corresponding to JxBrowser's {@code com.teamdev.jxbrowser.plugin.Plugins}
 * and obtained via {@code profile.plugins()}.
 *
 * <p><b>Difference from JxBrowser:</b> currently exposes {@link #settings()} only; {@code list()} for enumerating
 * plugin metadata and plugin allow callbacks are omitted because CEF does not expose a Chromium plugin service.
 */
public final class Plugins implements io.vlinx.webview.profile.ProfileService {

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


    private final PluginSettings settings;

    /** <b>Internal use only.</b> */
    public Plugins(PluginSettings settings) {
        this.settings = settings;
    }

    /** Returns the plugin settings (controlling whether the built-in PDF viewer is enabled). */
    public PluginSettings settings() {
        return settings;
    }
}
