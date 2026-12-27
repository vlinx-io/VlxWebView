package io.vlinx.webview.navigation.event;

import io.vlinx.webview.navigation.Navigation;

/** Base interface for navigation events. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.navigation.event.NavigationEvent}. */
public interface NavigationEvent {

    /** The {@link Navigation} instance that emitted this event. */
    Navigation navigation();
}
