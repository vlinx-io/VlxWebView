package io.vlinx.webview.protocol;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Encodes primitive fields into a protocol message body. All integers are big-endian, and strings
 * are encoded as {@code int32 byteLength + UTF-8 bytes}.
 *
 * <p>Intended for single-threaded message construction; not thread-safe.
 */
public final class BodyWriter {

    private final ByteArrayOutputStream out = new ByteArrayOutputStream(32);

    public BodyWriter u8(int value) {
        out.write(value & 0xFF);
        return this;
    }

    public BodyWriter u16(int value) {
        out.write((value >>> 8) & 0xFF);
        out.write(value & 0xFF);
        return this;
    }

    public BodyWriter i32(int value) {
        out.write((value >>> 24) & 0xFF);
        out.write((value >>> 16) & 0xFF);
        out.write((value >>> 8) & 0xFF);
        out.write(value & 0xFF);
        return this;
    }

    public BodyWriter i64(long value) {
        for (int shift = 56; shift >= 0; shift -= 8) {
            out.write((int) ((value >>> shift) & 0xFF));
        }
        return this;
    }

    /** Writes a 64-bit IEEE 754 floating-point value in raw 8-byte representation without decimal conversion. */
    public BodyWriter f64(double value) {
        return i64(Double.doubleToRawLongBits(value));
    }

    public BodyWriter string(String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        i32(bytes.length);
        out.writeBytes(bytes);
        return this;
    }

    /** Writes a length-prefixed binary slice using the same framing as {@link #string(String)}. */
    public BodyWriter bytes(byte[] value) {
        i32(value.length);
        out.writeBytes(value);
        return this;
    }

    /** Appends pre-encoded bytes verbatim for composing nested structures. */
    public BodyWriter raw(byte[] bytes) {
        out.writeBytes(bytes);
        return this;
    }

    public byte[] toBytes() {
        return out.toByteArray();
    }
}
