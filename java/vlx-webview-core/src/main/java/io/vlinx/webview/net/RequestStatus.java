package io.vlinx.webview.net;

/** Final outcome of a URL request. Values map to CEF's {@code cef_urlrequest_status_t}. */
public enum RequestStatus {

    /** Request has not started or its status is unknown. */
    UNKNOWN(0),
    /** Request completed successfully. */
    SUCCESS(1),
    /** Request is still in progress. Never reported in request completion events. */
    PENDING(2),
    /** Request was canceled--either aborted by the page or canceled during interception. */
    CANCELED(3),
    /** Request failed (e.g., connection failure, DNS resolution failure, or certificate error). */
    FAILED(4);

    private final int code;

    RequestStatus(int code) {
        this.code = code;
    }

    public int code() {
        return code;
    }

    public static RequestStatus fromCode(int code) {
        for (RequestStatus status : values()) {
            if (status.code == code) {
                return status;
            }
        }
        return UNKNOWN;
    }
}
