package io.vlinx.webview.swt;

import io.vlinx.webview.CursorType;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Cursor;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.PaletteData;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.widgets.Display;

import java.util.EnumMap;
import java.util.Map;

/**
 * Maps CEF {@link CursorType} values to SWT {@link Cursor} instances.
 *
 * <p>Follows the same strategy as {@code swing.Cursors}: unsupported shapes fall back to the
 * closest system cursor rather than drawing custom cursor bitmaps.
 *
 * <p><b>Resource ownership:</b> SWT system cursors are owned by {@link Display} and <b>must never
 * be disposed</b> by callers. However, SWT provides no built-in hidden cursor, so {@link CursorType#NONE}
 * constructs a custom transparent {@link Cursor} that <b>must be disposed</b> when the widget is
 * destroyed. Hence this class is instantiated per widget and disposed alongside it.
 */
final class SwtCursors {

    private final Display display;
    private final Map<CursorType, Integer> table = new EnumMap<>(CursorType.class);

    /** Lazily created hidden cursor owned by this instance and disposed with the widget. */
    private Cursor invisible;

    SwtCursors(Display display) {
        this.display = display;

        put(CursorType.POINTER, SWT.CURSOR_ARROW);
        put(CursorType.CROSS, SWT.CURSOR_CROSS);
        put(CursorType.HAND, SWT.CURSOR_HAND);
        put(CursorType.IBEAM, SWT.CURSOR_IBEAM);
        put(CursorType.WAIT, SWT.CURSOR_WAIT);
        put(CursorType.HELP, SWT.CURSOR_HELP);

        put(CursorType.EAST_RESIZE, SWT.CURSOR_SIZEE);
        put(CursorType.NORTH_RESIZE, SWT.CURSOR_SIZEN);
        put(CursorType.NORTH_EAST_RESIZE, SWT.CURSOR_SIZENE);
        put(CursorType.NORTH_WEST_RESIZE, SWT.CURSOR_SIZENW);
        put(CursorType.SOUTH_RESIZE, SWT.CURSOR_SIZES);
        put(CursorType.SOUTH_EAST_RESIZE, SWT.CURSOR_SIZESE);
        put(CursorType.SOUTH_WEST_RESIZE, SWT.CURSOR_SIZESW);
        put(CursorType.WEST_RESIZE, SWT.CURSOR_SIZEW);
        // SWT provides all four bidirectional resize cursors natively.
        put(CursorType.NORTH_SOUTH_RESIZE, SWT.CURSOR_SIZENS);
        put(CursorType.EAST_WEST_RESIZE, SWT.CURSOR_SIZEWE);
        put(CursorType.NORTH_EAST_SOUTH_WEST_RESIZE, SWT.CURSOR_SIZENESW);
        put(CursorType.NORTH_WEST_SOUTH_EAST_RESIZE, SWT.CURSOR_SIZENWSE);
        put(CursorType.COLUMN_RESIZE, SWT.CURSOR_SIZEWE);
        put(CursorType.ROW_RESIZE, SWT.CURSOR_SIZENS);

        put(CursorType.MOVE, SWT.CURSOR_SIZEALL);
        put(CursorType.VERTICAL_TEXT, SWT.CURSOR_IBEAM);
        put(CursorType.CELL, SWT.CURSOR_CROSS);
        put(CursorType.CONTEXT_MENU, SWT.CURSOR_ARROW);
        put(CursorType.ALIAS, SWT.CURSOR_HAND);
        put(CursorType.PROGRESS, SWT.CURSOR_APPSTARTING);
        put(CursorType.COPY, SWT.CURSOR_ARROW);
        // SWT provides a dedicated "not allowed" cursor shape.
        put(CursorType.NO_DROP, SWT.CURSOR_NO);
        put(CursorType.NOT_ALLOWED, SWT.CURSOR_NO);
        put(CursorType.ZOOM_IN, SWT.CURSOR_ARROW);
        put(CursorType.ZOOM_OUT, SWT.CURSOR_ARROW);
        // SWT lacks distinct open/closed grab hand cursors; approximate with hand and move cursors.
        put(CursorType.GRAB, SWT.CURSOR_HAND);
        put(CursorType.GRABBING, SWT.CURSOR_SIZEALL);

        // Middle-button panning and drag-and-drop states map to the move/hand/arrow cursors.
        put(CursorType.MIDDLE_PANNING, SWT.CURSOR_SIZEALL);
        put(CursorType.EAST_PANNING, SWT.CURSOR_SIZEALL);
        put(CursorType.NORTH_PANNING, SWT.CURSOR_SIZEALL);
        put(CursorType.NORTH_EAST_PANNING, SWT.CURSOR_SIZEALL);
        put(CursorType.NORTH_WEST_PANNING, SWT.CURSOR_SIZEALL);
        put(CursorType.SOUTH_PANNING, SWT.CURSOR_SIZEALL);
        put(CursorType.SOUTH_EAST_PANNING, SWT.CURSOR_SIZEALL);
        put(CursorType.SOUTH_WEST_PANNING, SWT.CURSOR_SIZEALL);
        put(CursorType.WEST_PANNING, SWT.CURSOR_SIZEALL);
        put(CursorType.MIDDLE_PANNING_VERTICAL, SWT.CURSOR_SIZEALL);
        put(CursorType.MIDDLE_PANNING_HORIZONTAL, SWT.CURSOR_SIZEALL);
        put(CursorType.DND_NONE, SWT.CURSOR_ARROW);
        put(CursorType.DND_MOVE, SWT.CURSOR_SIZEALL);
        put(CursorType.DND_COPY, SWT.CURSOR_ARROW);
        put(CursorType.DND_LINK, SWT.CURSOR_HAND);

        // Custom page bitmap cursors are not supported; fall back to the default arrow.
        put(CursorType.CUSTOM, SWT.CURSOR_ARROW);
    }

    private void put(CursorType type, int swtCursor) {
        table.put(type, swtCursor);
    }

    /** Returns the corresponding SWT cursor. Must only be called on the SWT UI thread. */
    Cursor of(CursorType type) {
        if (type == CursorType.NONE) {
            return invisible();
        }
        Integer swtCursor = table.get(type);
        // Fall back to default arrow for any unmapped future CEF cursor types.
        return display.getSystemCursor(swtCursor == null ? SWT.CURSOR_ARROW : swtCursor);
    }

    /**
     * Creates a hidden cursor from a fully transparent 16x16 bitmap.
     *
     * <p>Pages that hide the pointer (fullscreen video players or editors rendering custom cursors)
     * require an actual invisible cursor; falling back to the arrow would show two cursors at once.
     */
    private Cursor invisible() {
        if (invisible == null || invisible.isDisposed()) {
            // A 16x16 1-bit image with an all-zero mask is completely transparent.
            PaletteData palette = new PaletteData(new RGB(0, 0, 0), new RGB(255, 255, 255));
            ImageData source = new ImageData(16, 16, 1, palette);
            ImageData mask = new ImageData(16, 16, 1, palette);
            invisible = new Cursor(display, source, mask, 0, 0);
        }
        return invisible;
    }

    /** Called on widget disposal. Disposes only our custom hidden cursor; system cursors remain untouched. */
    void dispose() {
        if (invisible != null && !invisible.isDisposed()) {
            invisible.dispose();
        }
        invisible = null;
    }
}
