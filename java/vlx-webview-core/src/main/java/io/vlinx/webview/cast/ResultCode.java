package io.vlinx.webview.cast;

/** Result code of creating a media route, matching CEF's {@code cef_media_route_create_result_t}. */
public enum ResultCode {
    UNKNOWN_ERROR(0), OK(1), TIMED_OUT(2), CAST_SESSION_NOT_FOUND(3), RECEIVER_NOT_FOUND(4),
    INVALID_ORIGIN(5), OFF_THE_RECORD_MISMATCH(6), NO_SUPPORTED_PROVIDER(7), CANCELLED(8),
    CAST_SESSION_ALREADY_EXISTS(9), DESKTOP_PICKER_FAILED(10), CAST_SESSION_ALREADY_TERMINATED(11),
    REDUNDANT_REQUEST(12), USER_NOT_ALLOWED(13), NOTIFICATION_DISABLED(14);

    private final int code;

    ResultCode(int code) {
        this.code = code;
    }

    public int code() {
        return code;
    }

    public static ResultCode of(int code) {
        for (ResultCode value : values()) {
            if (value.code == code) {
                return value;
            }
        }
        return UNKNOWN_ERROR;
    }
}
