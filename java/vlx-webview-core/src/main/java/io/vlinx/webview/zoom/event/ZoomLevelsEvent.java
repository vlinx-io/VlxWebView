package io.vlinx.webview.zoom.event;

import io.vlinx.webview.zoom.ZoomLevels;

/** Common interface for zoom service events. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.zoom.event.ZoomLevelsEvent}. */
public interface ZoomLevelsEvent {

    /** Returns the zoom service that emitted this event. */
    ZoomLevels zoomLevels();
}
