package io.vlinx.webview.net.event;

import io.vlinx.webview.net.UrlRequest;
import io.vlinx.webview.net.UrlRequestStatus;

/**
 * Fired when a URL request finishes (whether succeeded, failed, or canceled).
 * Corresponds to {@code com.teamdev.jxbrowser.net.event.RequestCompleted} in JxBrowser.
 *
 * <p>Difference from JxBrowser: {@code isCached()} is not provided because the underlying engine (CEF)
 * does not report cache status upon request completion.
 */
public interface RequestCompleted extends NetworkEvent {

    UrlRequest urlRequest();

    /** HTTP status code, or {@code 0} if the request failed or was canceled. */
    int responseCode();

    UrlRequestStatus status();

    /** Network error reported by the engine, or {@link io.vlinx.webview.net.NetError#OK} on success. */
    io.vlinx.webview.net.NetError errorCode();
}
