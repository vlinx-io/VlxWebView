package io.vlinx.webview.net.event;

import io.vlinx.webview.net.UrlRequest;

/** Fired when a URL request receives an HTTP redirect response. Corresponds to {@code com.teamdev.jxbrowser.net.event.RedirectResponseCodeReceived} in JxBrowser. */
public interface RedirectResponseCodeReceived extends NetworkEvent {

    /** The redirected request (with its pre-redirect URL). */
    UrlRequest urlRequest();

    /** HTTP redirect status code, such as 301, 302, or 307. */
    int responseCode();

    /** Target URL of the redirect. */
    String newUrl();
}
