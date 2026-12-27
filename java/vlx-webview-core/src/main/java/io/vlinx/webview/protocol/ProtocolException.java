package io.vlinx.webview.protocol;

/** Thrown when incoming bytes violate protocol framing or encoding rules, such as out-of-range lengths or truncated payloads. */
public class ProtocolException extends RuntimeException {

    public ProtocolException(String message) {
        super(message);
    }
}
