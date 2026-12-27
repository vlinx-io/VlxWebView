package io.vlinx.webview.net;

/**
 * Type of resource requested. Values correspond one-to-one with CEF's {@code cef_resource_type_t}
 * (Chromium's resource classification).
 *
 * <p>Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.net.ResourceType}.
 */
public enum ResourceType {

    /** Top-level main-frame document (the page loaded in the address bar). */
    MAIN_FRAME(0),
    /** Sub-frame (iframe) document. */
    SUB_FRAME(1),
    STYLESHEET(2),
    SCRIPT(3),
    IMAGE(4),
    FONT_RESOURCE(5),
    SUB_RESOURCE(6),
    OBJECT(7),
    MEDIA(8),
    WORKER(9),
    SHARED_WORKER(10),
    PREFETCH(11),
    FAVICON(12),
    /** XMLHttpRequest and Fetch API requests. */
    XHR(13),
    PING(14),
    SERVICE_WORKER(15),
    CSP_REPORT(16),
    PLUGIN_RESOURCE(17),
    PRELOAD_MAIN_FRAME(19),
    PRELOAD_SUB_FRAME(20),
    JSON(21);

    private final int code;

    ResourceType(int code) {
        this.code = code;
    }

    public int code() {
        return code;
    }

    public static ResourceType fromCode(int code) {
        for (ResourceType type : values()) {
            if (type.code == code) {
                return type;
            }
        }
        return SUB_RESOURCE;   // Unrecognized values (from newer engine categories) fall back to SUB_RESOURCE; matching JxBrowser, which has no UNKNOWN
    }
}
