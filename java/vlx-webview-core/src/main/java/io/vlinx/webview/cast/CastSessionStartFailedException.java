package io.vlinx.webview.cast;

/** Thrown when starting a cast session fails; inspect {@link #code()} for the failure reason. */
public final class CastSessionStartFailedException extends RuntimeException {

    private final ResultCode code;

    public CastSessionStartFailedException(String message, ResultCode code) {
        super(message);
        this.code = code;
    }

    public ResultCode code() {
        return code;
    }
}
