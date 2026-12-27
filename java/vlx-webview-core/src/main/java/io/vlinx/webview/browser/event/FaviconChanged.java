package io.vlinx.webview.browser.event;

import io.vlinx.webview.ui.Bitmap;

/**
 * Indicates that the page favicon has changed. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.browser.event.FaviconChanged}.
 *
 * <p>Emitted only after the icon URL declared by the page changes and the icon is successfully downloaded;
 * not emitted if the page declares no favicon or if the download fails.
 */
public interface FaviconChanged extends BrowserEvent {

    /** Returns the new favicon bitmap in premultiplied BGRA format. */
    Bitmap favicon();
}
