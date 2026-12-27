package io.vlinx.webview;

/**
 * Bitmask flags for drag-and-drop operations, matching CEF's {@code cef_drag_operations_mask_t}.
 *
 * <p>Specifies which operations the drop target page is allowed to perform on the dragged payload.
 * When dragging files from the OS into a page, {@link #COPY} is typically used so the original files
 * remain untouched while the page receives file references.
 */
public final class DragOperations {

    public static final int NONE = 0;
    public static final int COPY = 1;
    public static final int LINK = 2;
    public static final int GENERIC = 4;
    public static final int PRIVATE = 8;
    public static final int MOVE = 16;
    public static final int DELETE = 32;
    /** Allows every operation and lets the page choose. */
    public static final int EVERY = 0xFFFFFFFF;

    private DragOperations() {
    }
}
