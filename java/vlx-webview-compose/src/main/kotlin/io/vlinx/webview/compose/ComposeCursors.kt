package io.vlinx.webview.compose

import androidx.compose.ui.input.pointer.PointerIcon
import io.vlinx.webview.CursorType
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Point
import java.awt.Toolkit
import java.awt.image.BufferedImage

/**
 * Maps CEF [CursorType] values to Compose Desktop [PointerIcon] instances.
 *
 * Compose Desktop windows are backed by AWT and `PointerIcon` accepts a [java.awt.Cursor],
 * so this mapping mirrors `swing/Cursors`. It is kept separate so `vlx-webview-compose`
 * does not depend on `vlx-webview-swing`.
 *
 * Shapes without an exact AWT equivalent map to the closest standard cursor rather than
 * drawing custom cursor bitmaps, with two special cases: `NONE` uses a transparent cursor so
 * pages that hide the pointer do not show a duplicate arrow, and `CUSTOM` falls back to the
 * default arrow.
 */
internal object ComposeCursors {

    private val table: Map<CursorType, PointerIcon> = buildMap {
        put(CursorType.POINTER, icon(Cursor.DEFAULT_CURSOR))
        put(CursorType.CROSS, icon(Cursor.CROSSHAIR_CURSOR))
        put(CursorType.HAND, icon(Cursor.HAND_CURSOR))
        put(CursorType.IBEAM, icon(Cursor.TEXT_CURSOR))
        put(CursorType.WAIT, icon(Cursor.WAIT_CURSOR))
        put(CursorType.HELP, icon(Cursor.DEFAULT_CURSOR))

        put(CursorType.EAST_RESIZE, icon(Cursor.E_RESIZE_CURSOR))
        put(CursorType.NORTH_RESIZE, icon(Cursor.N_RESIZE_CURSOR))
        put(CursorType.NORTH_EAST_RESIZE, icon(Cursor.NE_RESIZE_CURSOR))
        put(CursorType.NORTH_WEST_RESIZE, icon(Cursor.NW_RESIZE_CURSOR))
        put(CursorType.SOUTH_RESIZE, icon(Cursor.S_RESIZE_CURSOR))
        put(CursorType.SOUTH_EAST_RESIZE, icon(Cursor.SE_RESIZE_CURSOR))
        put(CursorType.SOUTH_WEST_RESIZE, icon(Cursor.SW_RESIZE_CURSOR))
        put(CursorType.WEST_RESIZE, icon(Cursor.W_RESIZE_CURSOR))
        // Bidirectional resize cursors lack distinct AWT constants; map to one axis direction.
        put(CursorType.NORTH_SOUTH_RESIZE, icon(Cursor.N_RESIZE_CURSOR))
        put(CursorType.EAST_WEST_RESIZE, icon(Cursor.E_RESIZE_CURSOR))
        put(CursorType.NORTH_EAST_SOUTH_WEST_RESIZE, icon(Cursor.NE_RESIZE_CURSOR))
        put(CursorType.NORTH_WEST_SOUTH_EAST_RESIZE, icon(Cursor.NW_RESIZE_CURSOR))
        put(CursorType.COLUMN_RESIZE, icon(Cursor.E_RESIZE_CURSOR))
        put(CursorType.ROW_RESIZE, icon(Cursor.N_RESIZE_CURSOR))

        put(CursorType.MOVE, icon(Cursor.MOVE_CURSOR))
        put(CursorType.VERTICAL_TEXT, icon(Cursor.TEXT_CURSOR))
        put(CursorType.CELL, icon(Cursor.CROSSHAIR_CURSOR))
        put(CursorType.CONTEXT_MENU, icon(Cursor.DEFAULT_CURSOR))
        put(CursorType.ALIAS, icon(Cursor.HAND_CURSOR))
        put(CursorType.PROGRESS, icon(Cursor.WAIT_CURSOR))
        put(CursorType.COPY, icon(Cursor.DEFAULT_CURSOR))
        put(CursorType.NO_DROP, icon(Cursor.DEFAULT_CURSOR))
        put(CursorType.NOT_ALLOWED, icon(Cursor.DEFAULT_CURSOR))
        put(CursorType.ZOOM_IN, icon(Cursor.DEFAULT_CURSOR))
        put(CursorType.ZOOM_OUT, icon(Cursor.DEFAULT_CURSOR))
        // Grabbing cursors: approximate open hand with HAND_CURSOR and closed fist with MOVE_CURSOR.
        put(CursorType.GRAB, icon(Cursor.HAND_CURSOR))
        put(CursorType.GRABBING, icon(Cursor.MOVE_CURSOR))

        // Middle-click panning and drag-move cursors map to MOVE_CURSOR.
        for (type in listOf(
            CursorType.MIDDLE_PANNING, CursorType.EAST_PANNING, CursorType.NORTH_PANNING,
            CursorType.NORTH_EAST_PANNING, CursorType.NORTH_WEST_PANNING, CursorType.SOUTH_PANNING,
            CursorType.SOUTH_EAST_PANNING, CursorType.SOUTH_WEST_PANNING, CursorType.WEST_PANNING,
            CursorType.MIDDLE_PANNING_VERTICAL, CursorType.MIDDLE_PANNING_HORIZONTAL,
            CursorType.DND_MOVE,
        )) {
            put(type, icon(Cursor.MOVE_CURSOR))
        }
        put(CursorType.DND_NONE, icon(Cursor.DEFAULT_CURSOR))
        put(CursorType.DND_COPY, icon(Cursor.DEFAULT_CURSOR))
        put(CursorType.DND_LINK, icon(Cursor.HAND_CURSOR))

        put(CursorType.CUSTOM, icon(Cursor.DEFAULT_CURSOR))
        put(CursorType.NONE, PointerIcon(invisibleCursor()))
    }

    private val fallback = icon(Cursor.DEFAULT_CURSOR)

    private fun icon(awtType: Int) = PointerIcon(Cursor.getPredefinedCursor(awtType))

    /**
     * Builds a transparent 1x1-or-larger custom cursor.
     *
     * Queries `getBestCursorSize` to satisfy platform cursor dimension constraints and falls
     * back to the default arrow cursor if custom cursors are unsupported (e.g. headless mode).
     */
    private fun invisibleCursor(): Cursor = try {
        val size: Dimension = Toolkit.getDefaultToolkit().getBestCursorSize(16, 16)
        val blank = BufferedImage(
            maxOf(1, size.width), maxOf(1, size.height), BufferedImage.TYPE_INT_ARGB,
        )
        Toolkit.getDefaultToolkit().createCustomCursor(blank, Point(0, 0), "vlx-invisible")
    } catch (e: RuntimeException) {
        Cursor.getPredefinedCursor(Cursor.DEFAULT_CURSOR)
    }

    /** Returns the mapped [PointerIcon], falling back to the default arrow for unknown types. */
    fun of(type: CursorType): PointerIcon = table[type] ?: fallback
}
