package io.vlinx.webview.zoom.event;

import io.vlinx.webview.net.Host;
import io.vlinx.webview.zoom.ZoomLevel;

/** Indicates that a page's zoom level changed. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.zoom.event.ZoomLevelChanged}. */
public interface ZoomLevelChanged extends ZoomLevelsEvent {

    /** Returns the new zoom level. */
    ZoomLevel level();

    /** Returns the host of the page whose zoom level changed. */
    Host host();
}
