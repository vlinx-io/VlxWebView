package io.vlinx.webview.net.callback;

import io.vlinx.webview.net.ByteData;
import io.vlinx.webview.net.FormData;
import io.vlinx.webview.net.HttpHeader;
import io.vlinx.webview.net.MultipartFormData;
import io.vlinx.webview.net.TextData;
import io.vlinx.webview.net.UploadData;
import io.vlinx.webview.net.UrlRequest;
import java.util.List;
import java.util.Objects;

/**
 * Invoked before a request body is sent, allowing the entire upload payload to be replaced.
 * Corresponds to {@code com.teamdev.jxbrowser.net.callback.BeforeSendUploadDataCallback} in JxBrowser.
 * Invoked only for requests that carry a body; if the callback throws an exception, {@code proceed()} is assumed.
 *
 * <p>When overridden, {@code Content-Type} is updated to match the replacement data type and
 * {@code Content-Length} is recalculated by the engine.
 *
 * <p>Differences from JxBrowser: {@link Params#uploadData()} reconstructs {@link FormData} or {@link TextData}
 * based on {@code Content-Type}, while multipart and other payloads are exposed as {@link ByteData};
 * file upload payloads do not expose file contents and appear empty.
 */
public interface BeforeSendUploadDataCallback
        extends NetworkSyncCallback<BeforeSendUploadDataCallback.Params, BeforeSendUploadDataCallback.Response> {

    /** Parameters for the outgoing upload request. */
    interface Params {

        UrlRequest urlRequest();

        /** Upload payload about to be sent. */
        UploadData uploadData();

        /** Request headers available at this stage (excluding headers added later by the engine). */
        List<HttpHeader> httpHeaders();
    }

    /** Callback response. */
    final class Response {

        private static final Response PROCEED = new Response(null);

        private final UploadData data;

        private Response(UploadData data) {
            this.data = data;
        }

        /** Replaces the upload payload with the given raw bytes. */
        public static Response override(ByteData data) {
            return new Response(Objects.requireNonNull(data, "data"));
        }

        /** Replaces the upload payload with the given text data. */
        public static Response override(TextData data) {
            return new Response(Objects.requireNonNull(data, "data"));
        }

        /** Replaces the upload payload with the given URL-encoded form data ({@code application/x-www-form-urlencoded}). */
        public static Response override(FormData data) {
            return new Response(Objects.requireNonNull(data, "data"));
        }

        /** Replaces the upload payload with the given multipart form data. */
        public static Response override(MultipartFormData data) {
            return new Response(Objects.requireNonNull(data, "data"));
        }

        /** Sends the original upload payload unchanged. */
        public static Response proceed() {
            return PROCEED;
        }

        /** Replacement upload data, or {@code null} when proceeding unchanged. <b>Internal use only.</b> */
        public UploadData data() {
            return data;
        }
    }
}
