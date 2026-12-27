package io.vlinx.webview.net.event;

import io.vlinx.webview.net.UrlRequest;

/**
 * Fired when the response for a URL request begins.
 * Corresponds to {@code com.teamdev.jxbrowser.net.event.ResponseStarted} in JxBrowser.
 *
 * <p><b>Difference from JxBrowser:</b> Dispatched as soon as response headers are received,
 * without waiting for the first body chunk.
 */
public interface ResponseStarted extends NetworkEvent {

    UrlRequest urlRequest();

    /** HTTP response status code. */
    int responseCode();
}
