package io.vlinx.webview.net;

import java.nio.charset.StandardCharsets;
import java.util.Objects;

/** Raw byte array upload payload. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.net.ByteData}. */
public interface ByteData extends UploadData {

    /** Encodes the given string as UTF-8 bytes. */
    static ByteData of(String data) {
        return of(Objects.requireNonNull(data, "data").getBytes(StandardCharsets.UTF_8));
    }

    static ByteData of(byte[] data) {
        return new UploadValues.Bytes(Objects.requireNonNull(data, "data").clone(), null);
    }

    static ByteData of(String data, ContentType contentType) {
        return of(Objects.requireNonNull(data, "data").getBytes(StandardCharsets.UTF_8), contentType);
    }

    static ByteData of(byte[] data, ContentType contentType) {
        return new UploadValues.Bytes(Objects.requireNonNull(data, "data").clone(), Objects.requireNonNull(contentType, "contentType"));
    }
}
