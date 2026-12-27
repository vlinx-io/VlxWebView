package io.vlinx.webview.ui;

/** Mouse wheel scroll mode, aligned with JxBrowser's {@code com.teamdev.jxbrowser.ui.ScrollType}. */
public enum ScrollType {
    /** Scrolls by unit increments, where deltas are measured in pixels. */
    UNIT_SCROLL,
    /** Scrolls by page/block increments, where deltas are measured in pages. */
    BLOCK_SCROLL
}
