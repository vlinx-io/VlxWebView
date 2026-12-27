package io.vlinx.webview.download.event;

/**
 * Reason why a download was interrupted. Constants and declaration order match JxBrowser 9.5.0's
 * {@code com.teamdev.jxbrowser.download.event.DownloadInterruptReason}.
 */
public enum DownloadInterruptReason {
    UNKNOWN,
    FILE_FAILED,
    FILE_ACCESS_DENIED,
    FILE_NO_SPACE,
    FILE_NAME_TOO_LONG,
    FILE_TOO_LARGE,
    FILE_VIRUS_INFECTED,
    FILE_TRANSIENT_ERROR,
    FILE_BLOCKED,
    FILE_SECURITY_CHECK_FAILED,
    FILE_TOO_SHORT,
    FILE_HASH_MISMATCH,
    FILE_SAME_AS_SOURCE,
    NETWORK_FAILED,
    NETWORK_TIMEOUT,
    NETWORK_DISCONNECTED,
    NETWORK_SERVER_DOWN,
    NETWORK_INVALID_REQUEST,
    SERVER_FAILED,
    SERVER_NO_RANGE,
    SERVER_BAD_CONTENT,
    SERVER_UNAUTHORIZED,
    SERVER_CERT_PROBLEM,
    SERVER_FORBIDDEN,
    SERVER_UNREACHABLE,
    SERVER_CONTENT_LENGTH_MISMATCH,
    USER_CANCELED,
    USER_SHUTDOWN,
    CRASH;

    /** Converts from the engine-level interrupt reason; values without a JxBrowser counterpart (such as cross-origin redirect) map to {@link #UNKNOWN}. <b>Internal use only</b>. */
    public static DownloadInterruptReason of(io.vlinx.webview.download.DownloadInterruptReason reason) {
        try {
            return valueOf(reason.name());
        } catch (IllegalArgumentException e) {
            return UNKNOWN;
        }
    }
}
