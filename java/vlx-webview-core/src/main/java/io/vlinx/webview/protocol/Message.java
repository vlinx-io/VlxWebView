package io.vlinx.webview.protocol;

/**
 * A control-plane protocol message.
 *
 * @param type      message type opcode; see {@link MessageType}
 * @param requestId request ID, or {@code 0} for one-way messages (events) that expect no response
 * @param body      message payload bytes (may be empty)
 */
public record Message(int type, int requestId, byte[] body) {

    public static final int HEADER_SIZE = 10;

    /**
     * Maximum allowed message body size in bytes. Exceeding this limit indicates a framing or
     * protocol error and causes the reader to close the connection.
     *
     * <p>The 16 MiB cap accommodates custom scheme responses, which send the entire payload in a
     * single message without streaming (large images or bundled scripts easily exceed 1 MiB). Most
     * other control-plane messages are only a few hundred bytes; this constant serves solely as a
     * safety bound and must match the constant of the same name in {@code protocol.h} on the host.
     */
    public static final int MAX_BODY_SIZE = 16 * 1024 * 1024;

    public static Message event(int type, byte[] body) {
        return new Message(type, 0, body);
    }

    public BodyReader reader() {
        return new BodyReader(body);
    }
}
