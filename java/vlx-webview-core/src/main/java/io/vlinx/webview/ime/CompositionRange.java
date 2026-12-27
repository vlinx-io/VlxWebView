package io.vlinx.webview.ime;

import java.awt.Rectangle;
import java.util.List;

/**
 * IME composition character bounds reported by the host for positioning the OS input method candidate window.
 *
 * <p>End-to-end flow: CEF's {@code OnImeCompositionRangeChanged} callback reports viewport-relative
 * character rectangles -> sent over the control protocol to Java -> converted to screen coordinates ->
 * returned to the OS input method via {@code InputMethodRequests.getTextLocation}.
 *
 * @param selection       selected sub-range within the active composition string
 * @param characterBounds bounding rectangle for each character in the composition string,
 *                        <b>in logical pixels relative to the top-left corner of the viewport</b>;
 *                        may be empty (e.g., when focus first enters an empty input field)
 */
public record CompositionRange(TextRange selection, List<Rectangle> characterBounds) {

    public CompositionRange {
        characterBounds = List.copyOf(characterBounds);
    }

    /**
     * Computes the caret rectangle where the IME candidate popup should anchor.
     *
     * <p>Uses the trailing right edge of the last composed character rectangle. Returns {@code null}
     * when {@code characterBounds} is empty so the caller can fall back to a default position.
     */
    public Rectangle caretBounds() {
        if (characterBounds.isEmpty()) {
            return null;
        }
        Rectangle last = characterBounds.get(characterBounds.size() - 1);
        return new Rectangle(last.x + last.width, last.y, 1, last.height);
    }
}
