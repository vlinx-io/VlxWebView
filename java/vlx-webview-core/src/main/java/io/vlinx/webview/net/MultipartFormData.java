package io.vlinx.webview.net;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Form data encoded as {@code multipart/form-data}, supporting file uploads; corresponds to
 * JxBrowser's {@code com.teamdev.jxbrowser.net.MultipartFormData}. Encoding is performed when
 * handed off to the engine, with {@link #boundary()} included in the outgoing {@code Content-Type}
 * header.
 *
 * <p>Matching JxBrowser: {@link #bytes()} returns an empty array for manually constructed instances.
 */
public final class MultipartFormData implements UploadData {

    /** A single form part: either a string value or a file. */
    public static final class Pair {

        private final String key;
        private final String stringValue;
        private final File fileValue;

        private Pair(String key, String stringValue, File fileValue) {
            this.key = Objects.requireNonNull(key);
            this.stringValue = stringValue;
            this.fileValue = fileValue;
        }

        public static Pair of(String key, String value) {
            return new Pair(key, Objects.requireNonNull(value), null);
        }

        public static Pair of(String key, File file) {
            return new Pair(key, null, Objects.requireNonNull(file));
        }

        public String key() {
            return key;
        }

        public Optional<String> stringValue() {
            return Optional.ofNullable(stringValue);
        }

        public Optional<File> fileValue() {
            return Optional.ofNullable(fileValue);
        }
    }

    private final List<Pair> data;
    private final String boundary;

    private MultipartFormData(List<Pair> data) {
        this.data = List.copyOf(data);
        this.boundary = "----vlx-webview" + UUID.randomUUID().toString().replace("-", "");
    }

    public static Builder newBuilder() {
        return new Builder();
    }

    public List<Pair> data() {
        return data;
    }

    /** The boundary string separating parts, written into the {@code Content-Type} header when sent to the engine. */
    public String boundary() {
        return boundary;
    }

    /** Raw bytes and Content-Type from an incoming request; null when constructed manually. */
    private byte[] requestBytes;
    private ContentType requestType;

    /** Associates this instance with an actual request. <b>Internal use only</b>; called by {@code Network} before invoking callbacks. */
    MultipartFormData associate(byte[] bytes, ContentType type) {
        this.requestBytes = bytes.clone();
        this.requestType = type;
        return this;
    }

    /** Returns the raw bytes of the associated request, or an empty array if constructed manually and not attached to a request (matching JxBrowser). */
    @Override
    public byte[] bytes() {
        return requestBytes == null ? new byte[0] : requestBytes.clone();
    }

    /** Returns the {@code Content-Type} header used when sending to the engine. <b>Internal use only</b>. */
    String wireContentType() {
        return "multipart/form-data; boundary=" + boundary;
    }

    /**
     * Encodes the form data into bytes. File parts backed by a file path are read here.
     * <b>Internal use only</b>; called when handing off to the engine.
     *
     * @throws UncheckedIOException if a referenced file cannot be read
     */
    byte[] encode() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            for (Pair pair : data) {
                write(out, "--" + boundary + "\r\n");
                if (pair.fileValue().isPresent()) {
                    File file = pair.fileValue().get();
                    write(out, "Content-Disposition: form-data; name=\"" + quote(pair.key())
                            + "\"; filename=\"" + quote(file.name()) + "\"\r\n");
                    write(out, "Content-Type: " + file.contentType() + "\r\n\r\n");
                    if (file.bytesValue().isPresent()) {
                        out.write(file.bytesValue().get());
                    } else if (file.pathValue().isPresent()) {
                        out.write(Files.readAllBytes(Path.of(file.pathValue().get())));
                    }
                } else {
                    write(out, "Content-Disposition: form-data; name=\"" + quote(pair.key())
                            + "\"\r\n\r\n");
                    write(out, pair.stringValue().orElse(""));
                }
                write(out, "\r\n");
            }
            write(out, "--" + boundary + "--\r\n");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    /** Returns the {@code Content-Type} of the associated request, or an empty content type if constructed manually (matching JxBrowser; finalized when sent to the engine). */
    @Override
    public ContentType contentType() {
        return requestType == null ? ContentTypeValue.EMPTY : requestType;
    }

    private static void write(ByteArrayOutputStream out, String text) {
        out.writeBytes(text.getBytes(StandardCharsets.UTF_8));
    }

    /** Escapes quotes and line breaks in field/file names according to RFC 7578. */
    private static String quote(String text) {
        return text.replace("\"", "%22").replace("\r", "%0D").replace("\n", "%0A");
    }

    public static final class Builder {

        private final List<Pair> data = new ArrayList<>();

        private Builder() {
        }

        public Builder addPair(Pair pair) {
            data.add(Objects.requireNonNull(pair));
            return this;
        }

        public MultipartFormData build() {
            return new MultipartFormData(data);
        }
    }
}
