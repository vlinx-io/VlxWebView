package io.vlinx.webview.net;

/**
 * Common interface for request upload payloads, corresponding to JxBrowser's
 * {@code com.teamdev.jxbrowser.net.UploadData}.
 *
 * <p>Matching JxBrowser: {@link #bytes()} returns the raw upload bytes associated with an actual
 * request; manually constructed form types ({@link FormData}, {@link MultipartFormData}) return an
 * empty array before being sent, as encoding occurs when handed off to the engine.
 */
public interface UploadData {

    byte[] bytes();

    ContentType contentType();
}
