package io.vlinx.webview.zoom;

import io.vlinx.webview.event.Observable;
import io.vlinx.webview.event.Observer;
import io.vlinx.webview.event.Subscription;
import io.vlinx.webview.zoom.event.ZoomLevelsEvent;

/**
 * Default zoom level configuration and zoom change notifications obtained via
 * {@code profile.zoomLevels()}. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.zoom.ZoomLevels}. An engine profile maintains its own profile-wide
 * instance governing all browsers in that profile, whereas a standalone {@code Profiles.at} profile
 * serves a single active browser instance and delegates directly to it.
 */
public final class ZoomLevels implements Observable<ZoomLevelsEvent>, io.vlinx.webview.profile.ProfileService {

    /** Owning profile; see {@link io.vlinx.webview.profile.ProfileService}. */
    private volatile io.vlinx.webview.profile.Profile owningProfile;

    @Override
    public io.vlinx.webview.profile.Profile profile() {
        return owningProfile;
    }

    /** Sets the owning profile. <b>Internal use only</b>. */
    public void profile(io.vlinx.webview.profile.Profile profile) {
        this.owningProfile = profile;
    }


    /** Browser-scoped zoom controller, or {@code null} for profile-level instances. */
    private final Zoom zoom;
    /** Profile-level default zoom level; updates are propagated to browsers in the profile via {@code applier}. */
    private volatile ZoomLevel profileDefault = ZoomLevel.P_100;
    private final java.util.function.Consumer<ZoomLevel> applier;
    final io.vlinx.webview.EventSubscriptions<ZoomLevelsEvent> subscriptions = new io.vlinx.webview.EventSubscriptions<>();

    ZoomLevels(Zoom zoom) {
        this.zoom = zoom;
        this.applier = null;
    }

    private ZoomLevels(java.util.function.Consumer<ZoomLevel> applier) {
        this.zoom = null;
        this.applier = applier;
    }

    /**
     * Creates a profile-level {@code ZoomLevels}. <b>Internal use only</b>: constructed by engine
     * {@code Profile.zoomLevels()}; changes to the default level are applied to every browser in
     * the profile via {@code applier}, and per-browser zoom changes are forwarded via
     * {@link #forward(ZoomLevels)}.
     */
    public static ZoomLevels forProfile(java.util.function.Consumer<ZoomLevel> applier) {
        return new ZoomLevels(java.util.Objects.requireNonNull(applier, "applier"));
    }

    /** Forwards zoom change events from a browser's {@code ZoomLevels} to this profile-level service. <b>Internal use only</b>. */
    public void forward(ZoomLevels browserLevels) {
        browserLevels.on(io.vlinx.webview.zoom.event.ZoomLevelChanged.class,
                event -> subscriptions.dispatch(new Forwarded(this, event.level(), event.host())));
    }

    private record Forwarded(ZoomLevels zoomLevels, ZoomLevel level, io.vlinx.webview.net.Host host)
            implements io.vlinx.webview.zoom.event.ZoomLevelChanged { }

    /** Returns the zoom level applied to pages without an explicit custom level; defaults to {@link ZoomLevel#P_100}. */
    public ZoomLevel defaultLevel() {
        if (zoom == null) return profileDefault;
        zoom.requireOpen();
        return zoom.defaultLevel();
    }

    /** Sets the default zoom level, waiting synchronously for host confirmation (across all browsers in the profile when profile-scoped). */
    public void defaultLevel(ZoomLevel level) {
        if (zoom == null) {
            profileDefault = java.util.Objects.requireNonNull(level, "level");
            applier.accept(level);
            return;
        }
        zoom.await(zoom.defaultLevelAsync(level));
    }

    @Override
    public <E extends ZoomLevelsEvent> Subscription on(Class<E> eventClass, Observer<E> observer) {
        return subscriptions.register(eventClass, observer);
    }
}
