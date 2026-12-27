package io.vlinx.webview.net;

import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;

/**
 * A file part in a multipart form upload, backed by either a local file path or an in-memory byte
 * array (mutually exclusive). Used with {@link MultipartFormData}.
 */
public final class File {

    private final String name;
    private final String contentType;
    private final String pathValue;
    private final byte[] bytesValue;

    private File(Builder builder) {
        this.name = builder.name;
        this.contentType = builder.contentType;
        this.pathValue = builder.pathValue;
        this.bytesValue = builder.bytesValue;
    }

    public static Builder newBuilder() {
        return new Builder();
    }

    /** The file name sent in the {@code filename="..."} disposition parameter. */
    public String name() {
        return name;
    }

    /** The {@code Content-Type} of this part; defaults to {@code application/octet-stream}. */
    public String contentType() {
        return contentType;
    }

    /** Returns the local file path when this part is backed by a file on disk. */
    public Optional<String> pathValue() {
        return Optional.ofNullable(pathValue);
    }

    /** Returns the raw byte payload when this part is backed by in-memory bytes. */
    public Optional<byte[]> bytesValue() {
        return Optional.ofNullable(bytesValue);
    }

    public static final class Builder {

        private String name = "";
        private String contentType = "application/octet-stream";
        private String pathValue;
        private byte[] bytesValue;

        private Builder() {
        }

        public Builder name(String value) {
            this.name = Objects.requireNonNull(value);
            return this;
        }

        public Builder contentType(String value) {
            this.contentType = Objects.requireNonNull(value);
            return this;
        }

        /** Reads content from a local file; mutually exclusive with {@link #bytesValue} (last setter wins). */
        public Builder pathValue(Path value) {
            this.pathValue = Objects.requireNonNull(value).toString();
            this.bytesValue = null;
            return this;
        }

        /** Supplies raw bytes directly; mutually exclusive with {@link #pathValue} (last setter wins). */
        public Builder bytesValue(byte[] value) {
            this.bytesValue = Objects.requireNonNull(value).clone();
            this.pathValue = null;
            return this;
        }

        public File build() {
            return new File(this);
        }
    }
}
