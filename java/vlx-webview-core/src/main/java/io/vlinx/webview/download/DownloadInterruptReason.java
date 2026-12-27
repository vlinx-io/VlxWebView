package io.vlinx.webview.download;

/**
 * Reason why a download was interrupted. Constant names match JxBrowser's
 * {@code com.teamdev.jxbrowser.download.event.DownloadInterruptReason} one-to-one, while the
 * numeric codes originate from CEF's {@code cef_download_interrupt_reason_t}.
 *
 * <p>Because Chromium's underlying table is non-contiguous, explicit numeric codes are stored
 * rather than relying on enum ordinals.
 */
public enum DownloadInterruptReason {

    NONE(0),
    FILE_FAILED(1),
    FILE_ACCESS_DENIED(2),
    FILE_NO_SPACE(3),
    FILE_NAME_TOO_LONG(5),
    FILE_TOO_LARGE(6),
    FILE_VIRUS_INFECTED(7),
    FILE_TRANSIENT_ERROR(10),
    FILE_BLOCKED(11),
    FILE_SECURITY_CHECK_FAILED(12),
    FILE_TOO_SHORT(13),
    FILE_HASH_MISMATCH(14),
    FILE_SAME_AS_SOURCE(15),
    NETWORK_FAILED(20),
    NETWORK_TIMEOUT(21),
    NETWORK_DISCONNECTED(22),
    NETWORK_SERVER_DOWN(23),
    NETWORK_INVALID_REQUEST(24),
    SERVER_FAILED(30),
    SERVER_NO_RANGE(31),
    SERVER_BAD_CONTENT(33),
    SERVER_UNAUTHORIZED(34),
    SERVER_CERT_PROBLEM(35),
    SERVER_FORBIDDEN(36),
    SERVER_UNREACHABLE(37),
    SERVER_CONTENT_LENGTH_MISMATCH(38),
    SERVER_CROSS_ORIGIN_REDIRECT(39),
    USER_CANCELED(40),
    USER_SHUTDOWN(41),
    CRASH(50),
    /** Unrecognized reason code not listed above (e.g. a newly added CEF constant). */
    UNKNOWN(-1);

    private final int code;

    DownloadInterruptReason(int code) {
        this.code = code;
    }

    public int code() {
        return code;
    }

    public static DownloadInterruptReason fromCode(int code) {
        for (DownloadInterruptReason reason : values()) {
            if (reason.code == code) {
                return reason;
            }
        }
        return UNKNOWN;
    }
}
