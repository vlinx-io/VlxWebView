package io.vlinx.webview.net;

/** Result status of a URL request, matching {@code com.teamdev.jxbrowser.net.UrlRequestStatus} in JxBrowser 9.5.0. */
public enum UrlRequestStatus {
    UNKNOWN,
    URL_REQUEST_STATUS_SUCCESS,
    URL_REQUEST_STATUS_IO_PENDING,
    URL_REQUEST_STATUS_CANCELED,
    URL_REQUEST_STATUS_FAILED;

    /** <b>Internal use only.</b> */
    public static UrlRequestStatus of(RequestStatus status) {
        return switch (status) {
            case SUCCESS -> URL_REQUEST_STATUS_SUCCESS;
            case PENDING -> URL_REQUEST_STATUS_IO_PENDING;
            case CANCELED -> URL_REQUEST_STATUS_CANCELED;
            case FAILED -> URL_REQUEST_STATUS_FAILED;
            default -> UNKNOWN;
        };
    }
}
