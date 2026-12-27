package io.vlinx.webview.net.event;

import io.vlinx.webview.net.UrlRequest;

/** Fired when the underlying request object is released after {@link RequestCompleted}. Corresponds to {@code com.teamdev.jxbrowser.net.event.RequestDestroyed} in JxBrowser. */
public interface RequestDestroyed extends NetworkEvent {

    UrlRequest urlRequest();
}
