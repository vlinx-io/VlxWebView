package io.vlinx.webview;

/**
 * Mouse cursor shapes corresponding 1-to-1 with CEF's {@code cef_cursor_type_t}.
 * <b>Do not reorder constants</b> because ordinal indices are transmitted directly over the wire protocol.
 *
 * <p>Chromium computes the desired cursor shape from the hovered DOM element (hand over links,
 * I-beam over text, resize arrows over splitters). In off-screen rendering mode there is no native
 * browser window to update the OS cursor automatically, so the UI layer must apply cursor changes
 * from {@link BrowserEvent.CursorChanged}.
 *
 * <p>AWT cursor mappings live in {@code swing.Cursors}; this enum stays toolkit-independent so
 * Swing, JavaFX, SWT, and Compose modules can each map to their own cursor representations.
 */
public enum CursorType {

    POINTER,
    CROSS,
    HAND,
    IBEAM,
    WAIT,
    HELP,
    EAST_RESIZE,
    NORTH_RESIZE,
    NORTH_EAST_RESIZE,
    NORTH_WEST_RESIZE,
    SOUTH_RESIZE,
    SOUTH_EAST_RESIZE,
    SOUTH_WEST_RESIZE,
    WEST_RESIZE,
    NORTH_SOUTH_RESIZE,
    EAST_WEST_RESIZE,
    NORTH_EAST_SOUTH_WEST_RESIZE,
    NORTH_WEST_SOUTH_EAST_RESIZE,
    COLUMN_RESIZE,
    ROW_RESIZE,
    MIDDLE_PANNING,
    EAST_PANNING,
    NORTH_PANNING,
    NORTH_EAST_PANNING,
    NORTH_WEST_PANNING,
    SOUTH_PANNING,
    SOUTH_EAST_PANNING,
    SOUTH_WEST_PANNING,
    WEST_PANNING,
    MOVE,
    VERTICAL_TEXT,
    CELL,
    CONTEXT_MENU,
    ALIAS,
    PROGRESS,
    NO_DROP,
    COPY,
    /** Cursor hidden by the page (e.g., fullscreen video player or custom-drawn editor caret). */
    NONE,
    NOT_ALLOWED,
    ZOOM_IN,
    ZOOM_OUT,
    GRAB,
    GRABBING,
    MIDDLE_PANNING_VERTICAL,
    MIDDLE_PANNING_HORIZONTAL,
    /** Custom image cursor requested by the page; currently falls back to the default arrow in UI layers. */
    CUSTOM,
    DND_NONE,
    DND_MOVE,
    DND_COPY,
    DND_LINK;

    private static final CursorType[] VALUES = values();

    /** Resolves a cursor type from its protocol wire ordinal, falling back to {@link #POINTER} if out of range. */
    public static CursorType fromCode(int code) {
        return code >= 0 && code < VALUES.length ? VALUES[code] : POINTER;
    }

    public int code() {
        return ordinal();
    }
}
