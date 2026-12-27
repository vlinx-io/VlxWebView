package io.vlinx.webview.javafx;

import io.vlinx.webview.CursorType;
import javafx.scene.Cursor;

import java.util.EnumMap;
import java.util.Map;

/**
 * Maps CEF cursor types to JavaFX {@link Cursor} instances.
 *
 * <p>Follows the same approach as {@code swing.Cursors}: map unsupported cursor shapes to the
 * closest standard cursor without custom cursor rendering. JavaFX provides three built-in cursor
 * shapes that AWT lacks, avoiding fallbacks in those cases:
 *
 * <ul>
 *   <li>{@link Cursor#NONE} -- used when the page hides the pointer explicitly (AWT requires
 *       creating a transparent custom cursor image, whereas JavaFX provides {@code NONE} out of the box).</li>
 *   <li>{@link Cursor#OPEN_HAND} and {@link Cursor#CLOSED_HAND} -- used for {@code grab} and
 *       {@code grabbing}, where AWT must fall back to hand and move cursors.</li>
 * </ul>
 */
final class FxCursors {

    private static final Map<CursorType, Cursor> TABLE = new EnumMap<>(CursorType.class);

    static {
        TABLE.put(CursorType.POINTER, Cursor.DEFAULT);
        TABLE.put(CursorType.CROSS, Cursor.CROSSHAIR);
        TABLE.put(CursorType.HAND, Cursor.HAND);
        TABLE.put(CursorType.IBEAM, Cursor.TEXT);
        TABLE.put(CursorType.WAIT, Cursor.WAIT);
        TABLE.put(CursorType.HELP, Cursor.DEFAULT);

        TABLE.put(CursorType.EAST_RESIZE, Cursor.E_RESIZE);
        TABLE.put(CursorType.NORTH_RESIZE, Cursor.N_RESIZE);
        TABLE.put(CursorType.NORTH_EAST_RESIZE, Cursor.NE_RESIZE);
        TABLE.put(CursorType.NORTH_WEST_RESIZE, Cursor.NW_RESIZE);
        TABLE.put(CursorType.SOUTH_RESIZE, Cursor.S_RESIZE);
        TABLE.put(CursorType.SOUTH_EAST_RESIZE, Cursor.SE_RESIZE);
        TABLE.put(CursorType.SOUTH_WEST_RESIZE, Cursor.SW_RESIZE);
        TABLE.put(CursorType.WEST_RESIZE, Cursor.W_RESIZE);
        // Bidirectional resize cursors: JavaFX has horizontal and vertical resize cursors, while diagonal ones map to one corner.
        TABLE.put(CursorType.NORTH_SOUTH_RESIZE, Cursor.V_RESIZE);
        TABLE.put(CursorType.EAST_WEST_RESIZE, Cursor.H_RESIZE);
        TABLE.put(CursorType.NORTH_EAST_SOUTH_WEST_RESIZE, Cursor.NE_RESIZE);
        TABLE.put(CursorType.NORTH_WEST_SOUTH_EAST_RESIZE, Cursor.NW_RESIZE);
        TABLE.put(CursorType.COLUMN_RESIZE, Cursor.H_RESIZE);
        TABLE.put(CursorType.ROW_RESIZE, Cursor.V_RESIZE);

        TABLE.put(CursorType.MOVE, Cursor.MOVE);
        TABLE.put(CursorType.VERTICAL_TEXT, Cursor.TEXT);
        TABLE.put(CursorType.CELL, Cursor.CROSSHAIR);
        TABLE.put(CursorType.CONTEXT_MENU, Cursor.DEFAULT);
        TABLE.put(CursorType.ALIAS, Cursor.HAND);
        TABLE.put(CursorType.PROGRESS, Cursor.WAIT);
        TABLE.put(CursorType.COPY, Cursor.DEFAULT);
        TABLE.put(CursorType.NO_DROP, Cursor.DEFAULT);
        TABLE.put(CursorType.NOT_ALLOWED, Cursor.DEFAULT);
        TABLE.put(CursorType.ZOOM_IN, Cursor.DEFAULT);
        TABLE.put(CursorType.ZOOM_OUT, Cursor.DEFAULT);
        TABLE.put(CursorType.GRAB, Cursor.OPEN_HAND);
        TABLE.put(CursorType.GRABBING, Cursor.CLOSED_HAND);

        // Middle-click panning and drag-and-drop states map to the move or default/hand cursors.
        TABLE.put(CursorType.MIDDLE_PANNING, Cursor.MOVE);
        TABLE.put(CursorType.EAST_PANNING, Cursor.MOVE);
        TABLE.put(CursorType.NORTH_PANNING, Cursor.MOVE);
        TABLE.put(CursorType.NORTH_EAST_PANNING, Cursor.MOVE);
        TABLE.put(CursorType.NORTH_WEST_PANNING, Cursor.MOVE);
        TABLE.put(CursorType.SOUTH_PANNING, Cursor.MOVE);
        TABLE.put(CursorType.SOUTH_EAST_PANNING, Cursor.MOVE);
        TABLE.put(CursorType.SOUTH_WEST_PANNING, Cursor.MOVE);
        TABLE.put(CursorType.WEST_PANNING, Cursor.MOVE);
        TABLE.put(CursorType.MIDDLE_PANNING_VERTICAL, Cursor.MOVE);
        TABLE.put(CursorType.MIDDLE_PANNING_HORIZONTAL, Cursor.MOVE);
        TABLE.put(CursorType.DND_NONE, Cursor.DEFAULT);
        TABLE.put(CursorType.DND_MOVE, Cursor.MOVE);
        TABLE.put(CursorType.DND_COPY, Cursor.DEFAULT);
        TABLE.put(CursorType.DND_LINK, Cursor.HAND);

        // Custom image cursors provided by web pages are not rendered here; fall back to the default arrow.
        TABLE.put(CursorType.CUSTOM, Cursor.DEFAULT);
        TABLE.put(CursorType.NONE, Cursor.NONE);
    }

    private FxCursors() {
    }

    /** Returns the corresponding JavaFX cursor, falling back to {@link Cursor#DEFAULT} for unmapped CEF cursor types. */
    static Cursor of(CursorType type) {
        return TABLE.getOrDefault(type, Cursor.DEFAULT);
    }
}
