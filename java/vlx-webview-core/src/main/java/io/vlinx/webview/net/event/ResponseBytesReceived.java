package io.vlinx.webview.net.event;

import io.vlinx.webview.net.MimeType;
import io.vlinx.webview.net.UrlRequest;
import java.util.Optional;

/**
 * Fired when a chunk of response body bytes is received.
 * Corresponds to {@code com.teamdev.jxbrowser.net.event.ResponseBytesReceived} in JxBrowser.
 * A single response may arrive in multiple chunks, dispatched in order of arrival.
 *
 * <p>Subscribing to this event copies every byte of every response on the page across the process
 * boundary; subscribe only when actually needed.
 */
public interface ResponseBytesReceived extends NetworkEvent {

    UrlRequest urlRequest();

    /** Response MIME type, or empty if omitted by the server. */
    Optional<MimeType> mimeType();

    /** Response character set, or empty if omitted by the server. */
    Optional<String> charset();

    /** Bytes of this chunk, returning a defensive copy on each call. */
    byte[] data();
}
