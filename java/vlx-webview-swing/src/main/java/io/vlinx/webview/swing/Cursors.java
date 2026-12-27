package io.vlinx.webview.swing;

import io.vlinx.webview.CursorType;

import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Point;
import java.awt.Toolkit;
import java.awt.image.BufferedImage;
import java.util.EnumMap;
import java.util.Map;

/**
 * Maps CEF {@link CursorType} values to AWT/Swing {@link Cursor} instances.
 *
 * <h2>Why the Mapping Is Many-to-One</h2>
 *
 * <p>Chromium defines roughly fifty cursor shapes, whereas AWT provides fourteen predefined
 * system cursors. Unmatched shapes map to the closest predefined AWT equivalent: {@code not-allowed}
 * and {@code help} fall back to the default arrow, directional panning cursors map to
 * {@link Cursor#MOVE_CURSOR}, and table cell selection maps to {@link Cursor#CROSSHAIR_CURSOR}.
 * Using native predefined cursors avoids maintaining custom bitmap cursors across HiDPI scales and
 * OS dark/light cursor themes.
 *
 * <p>Two special cases:
 *
 * <ul>
 *   <li><b>{@link CursorType#NONE}</b> is used when a page intentionally hides the pointer (for
 *       example, fullscreen video players or editors drawing a custom cursor). Falling back to an
 *       arrow would leave a ghost OS pointer on screen, so we construct a custom cursor backed by
 *       a fully transparent {@link BufferedImage}.</li>
 *   <li><b>{@link CursorType#CUSTOM}</b> indicates a page-supplied image cursor, which currently
 *       falls back to the default arrow.</li>
 * </ul>
 */
public final class Cursors {

    private static final Map<CursorType, Cursor> TABLE = new EnumMap<>(CursorType.class);

    static {
        put(CursorType.POINTER, Cursor.DEFAULT_CURSOR);
        put(CursorType.CROSS, Cursor.CROSSHAIR_CURSOR);
        put(CursorType.HAND, Cursor.HAND_CURSOR);
        put(CursorType.IBEAM, Cursor.TEXT_CURSOR);
        put(CursorType.WAIT, Cursor.WAIT_CURSOR);
        put(CursorType.HELP, Cursor.DEFAULT_CURSOR);

        put(CursorType.EAST_RESIZE, Cursor.E_RESIZE_CURSOR);
        put(CursorType.NORTH_RESIZE, Cursor.N_RESIZE_CURSOR);
        put(CursorType.NORTH_EAST_RESIZE, Cursor.NE_RESIZE_CURSOR);
        put(CursorType.NORTH_WEST_RESIZE, Cursor.NW_RESIZE_CURSOR);
        put(CursorType.SOUTH_RESIZE, Cursor.S_RESIZE_CURSOR);
        put(CursorType.SOUTH_EAST_RESIZE, Cursor.SE_RESIZE_CURSOR);
        put(CursorType.SOUTH_WEST_RESIZE, Cursor.SW_RESIZE_CURSOR);
        put(CursorType.WEST_RESIZE, Cursor.W_RESIZE_CURSOR);
        // Bidirectional resize cursors lack distinct AWT constants; map each to one axis endpoint.
        put(CursorType.NORTH_SOUTH_RESIZE, Cursor.N_RESIZE_CURSOR);
        put(CursorType.EAST_WEST_RESIZE, Cursor.E_RESIZE_CURSOR);
        put(CursorType.NORTH_EAST_SOUTH_WEST_RESIZE, Cursor.NE_RESIZE_CURSOR);
        put(CursorType.NORTH_WEST_SOUTH_EAST_RESIZE, Cursor.NW_RESIZE_CURSOR);
        // Column and row splitter cursors correspond to horizontal and vertical resize arrows.
        put(CursorType.COLUMN_RESIZE, Cursor.E_RESIZE_CURSOR);
        put(CursorType.ROW_RESIZE, Cursor.N_RESIZE_CURSOR);

        put(CursorType.MOVE, Cursor.MOVE_CURSOR);
        put(CursorType.VERTICAL_TEXT, Cursor.TEXT_CURSOR);
        put(CursorType.CELL, Cursor.CROSSHAIR_CURSOR);
        put(CursorType.CONTEXT_MENU, Cursor.DEFAULT_CURSOR);
        put(CursorType.ALIAS, Cursor.HAND_CURSOR);
        put(CursorType.PROGRESS, Cursor.WAIT_CURSOR);
        put(CursorType.COPY, Cursor.DEFAULT_CURSOR);
        put(CursorType.NO_DROP, Cursor.DEFAULT_CURSOR);
        put(CursorType.NOT_ALLOWED, Cursor.DEFAULT_CURSOR);
        put(CursorType.ZOOM_IN, Cursor.DEFAULT_CURSOR);
        put(CursorType.ZOOM_OUT, Cursor.DEFAULT_CURSOR);
        // Approximate open-hand grab and closed-hand grabbing with HAND and MOVE cursors.
        put(CursorType.GRAB, Cursor.HAND_CURSOR);
        put(CursorType.GRABBING, Cursor.MOVE_CURSOR);

        // Middle-click panning and drag-and-drop movement cursors map to MOVE_CURSOR.
        put(CursorType.MIDDLE_PANNING, Cursor.MOVE_CURSOR);
        put(CursorType.EAST_PANNING, Cursor.MOVE_CURSOR);
        put(CursorType.NORTH_PANNING, Cursor.MOVE_CURSOR);
        put(CursorType.NORTH_EAST_PANNING, Cursor.MOVE_CURSOR);
        put(CursorType.NORTH_WEST_PANNING, Cursor.MOVE_CURSOR);
        put(CursorType.SOUTH_PANNING, Cursor.MOVE_CURSOR);
        put(CursorType.SOUTH_EAST_PANNING, Cursor.MOVE_CURSOR);
        put(CursorType.SOUTH_WEST_PANNING, Cursor.MOVE_CURSOR);
        put(CursorType.WEST_PANNING, Cursor.MOVE_CURSOR);
        put(CursorType.MIDDLE_PANNING_VERTICAL, Cursor.MOVE_CURSOR);
        put(CursorType.MIDDLE_PANNING_HORIZONTAL, Cursor.MOVE_CURSOR);
        put(CursorType.DND_NONE, Cursor.DEFAULT_CURSOR);
        put(CursorType.DND_MOVE, Cursor.MOVE_CURSOR);
        put(CursorType.DND_COPY, Cursor.DEFAULT_CURSOR);
        put(CursorType.DND_LINK, Cursor.HAND_CURSOR);

        put(CursorType.CUSTOM, Cursor.DEFAULT_CURSOR);
        TABLE.put(CursorType.NONE, invisibleCursor());
    }

    private static void put(CursorType type, int awtType) {
        TABLE.put(type, Cursor.getPredefinedCursor(awtType));
    }

    /**
     * Creates a transparent invisible cursor using the platform's preferred cursor dimensions,
     * falling back to {@link Cursor#DEFAULT_CURSOR} in headless or restricted environments so
     * static initialization never fails.
     */
    private static Cursor invisibleCursor() {
        try {
            Dimension size = Toolkit.getDefaultToolkit().getBestCursorSize(16, 16);
            int width = Math.max(1, size.width);
            int height = Math.max(1, size.height);
            BufferedImage blank = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            return Toolkit.getDefaultToolkit()
                    .createCustomCursor(blank, new Point(0, 0), "vlx-invisible");
        } catch (RuntimeException e) {
            return Cursor.getPredefinedCursor(Cursor.DEFAULT_CURSOR);
        }
    }

    /** Returns the AWT {@link Cursor} corresponding to {@code type}, or the default arrow if unmapped. */
    public static Cursor of(CursorType type) {
        return TABLE.getOrDefault(type, Cursor.getPredefinedCursor(Cursor.DEFAULT_CURSOR));
    }

    private Cursors() {
    }
}
