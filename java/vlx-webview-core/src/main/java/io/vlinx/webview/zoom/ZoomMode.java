package io.vlinx.webview.zoom;

/**
 * Scope at which zoom levels are remembered. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.zoom.ZoomMode}.
 */
public enum ZoomMode {

    /**
     * Remember zoom levels per origin (the default). Matches standard browser behavior: zooming
     * {@code a.com} to 150% leaves {@code b.com} at 100%, and returning to {@code a.com} restores 150%.
     */
    PER_ORIGIN(0),

    /** Remember zoom level per browser instance. Every site opened in this browser shares the same zoom level. */
    PER_BROWSER(1);

    private final int code;

    ZoomMode(int code) {
        this.code = code;
    }

    public int code() {
        return code;
    }

    public static ZoomMode fromCode(int code) {
        return code == 1 ? PER_BROWSER : PER_ORIGIN;
    }
}
