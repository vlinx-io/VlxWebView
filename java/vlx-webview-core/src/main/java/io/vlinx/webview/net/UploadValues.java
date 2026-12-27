package io.vlinx.webview.net;

import java.nio.charset.StandardCharsets;

/** Value implementations and wire encoding for upload payloads. <b>Internal use only</b>: encoding is performed when handed off to the engine. */
public final class UploadValues {

    private UploadValues() {
    }

    record Bytes(byte[] data, ContentType given) implements ByteData {
        @Override
        public byte[] bytes() {
            return data.clone();
        }

        @Override
        public ContentType contentType() {
            return given != null ? given : ContentTypeValue.EMPTY;
        }
    }

    /** Manually constructed instances have null {@code requestBytes} and {@code requestType}, yielding an empty byte array and empty content type (matching JxBrowser). */
    record Text(String data, byte[] requestBytes, ContentType requestType) implements TextData {
        @Override
        public byte[] bytes() {
            return requestBytes == null ? new byte[0] : requestBytes.clone();
        }

        @Override
        public ContentType contentType() {
            return requestType == null ? ContentTypeValue.EMPTY : requestType;
        }
    }

    /** Encodes the upload body to pass to the engine. Form payloads are encoded here. */
    public static byte[] body(UploadData data) {
        if (data instanceof FormData form) return form.encode();
        if (data instanceof MultipartFormData form) return form.encode();
        if (data instanceof Text text) return text.data().getBytes(StandardCharsets.UTF_8);
        return data.bytes();
    }

    /**
     * Returns the {@code Content-Type} header to enforce when sending to the engine, or {@code null}
     * if none should be forced (when {@link ByteData} has no explicit type, the caller preserves any
     * user-supplied {@code Content-Type} header or applies a default).
     */
    public static String forcedContentType(UploadData data) {
        if (data instanceof Bytes bytes) return bytes.given() == null ? null : bytes.given().toString();
        if (data instanceof FormData form) return form.wireContentType();
        if (data instanceof MultipartFormData form) return form.wireContentType();
        if (data instanceof TextData) return "text/plain; charset=UTF-8";
        return data.contentType().mediaType().isEmpty() ? null : data.contentType().toString();
    }
}
