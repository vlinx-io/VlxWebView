package io.vlinx.webview.fullscreen.event;

import io.vlinx.webview.fullscreen.FullScreen;

/** Base interface for page content full-screen lifecycle events. */
public interface FullScreenEvent {

    /** Returns the {@link FullScreen} service that emitted this event. */
    FullScreen fullScreen();
}
