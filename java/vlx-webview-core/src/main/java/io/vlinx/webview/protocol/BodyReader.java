package io.vlinx.webview.protocol;

import java.nio.charset.StandardCharsets;

/**
 * Decodes primitive fields sequentially from a protocol message body in the exact order written by
 * the sender.
 *
 * <p>Throws {@link ProtocolException} rather than returning truncated data whenever a read would
 * exceed the message body bounds.
 */
public final class BodyReader {

    private final byte[] body;
    private int pos;

    public BodyReader(byte[] body) {
        this.body = body;
    }

    public int u8() {
        require(1);
        return body[pos++] & 0xFF;
    }

    public int u16() {
        require(2);
        return ((body[pos++] & 0xFF) << 8) | (body[pos++] & 0xFF);
    }

    public int i32() {
        require(4);
        return ((body[pos++] & 0xFF) << 24)
                | ((body[pos++] & 0xFF) << 16)
                | ((body[pos++] & 0xFF) << 8)
                | (body[pos++] & 0xFF);
    }

    public long i64() {
        require(8);
        long value = 0;
        for (int i = 0; i < 8; i++) {
            value = value << 8 | (body[pos++] & 0xFFL);
        }
        return value;
    }

    public double f64() {
        return Double.longBitsToDouble(i64());
    }

    public String string() {
        int length = i32();
        if (length < 0) {
            throw new ProtocolException("Negative string length: " + length);
        }
        require(length);
        String value = new String(body, pos, length, StandardCharsets.UTF_8);
        pos += length;
        return value;
    }

    /** Reads a length-prefixed binary slice encoded identically to a string without UTF-8 decoding. */
    public byte[] bytes() {
        int length = i32();
        if (length < 0) {
            throw new ProtocolException("Negative byte array length: " + length);
        }
        require(length);
        byte[] value = new byte[length];
        System.arraycopy(body, pos, value, 0, length);
        pos += length;
        return value;
    }

    /** Returns the number of unread bytes remaining in the message body, useful for optional versioned trailing fields. */
    public int remaining() { return body.length - pos; }

    private void require(int count) {
        if (count < 0 || count > body.length - pos) {
            throw new ProtocolException(
                    "Message body read out of bounds: needed " + count + " bytes, but only " + (body.length - pos) + " bytes remaining");
        }
    }
}
