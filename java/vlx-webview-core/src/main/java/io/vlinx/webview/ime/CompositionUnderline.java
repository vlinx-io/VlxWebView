package io.vlinx.webview.ime;

/**
 * Underline styling for a segment of an active IME composition (pre-edit) string.
 *
 * <p>During IME composition, uncommitted pre-edit text is typically underlined in segments, with the
 * actively edited clause rendered using a thick underline and remaining clauses using a thin underline.
 * This record describes one such segment.
 *
 * @param from            inclusive start character offset within the composition string
 * @param to              exclusive end character offset within the composition string
 * @param color           underline ARGB color; {@code 0} uses the page's foreground text color
 * @param backgroundColor segment background ARGB color; {@code 0} means transparent
 * @param thick           whether to draw a thick underline
 * @param style           underline stroke style
 */
public record CompositionUnderline(int from,
                                   int to,
                                   int color,
                                   int backgroundColor,
                                   boolean thick,
                                   UnderlineStyle style) {

    /** Underline stroke style matching CEF's {@code cef_composition_underline_style_t}. */
    public enum UnderlineStyle {
        SOLID, DOT, DASH, NONE;

        public int code() {
            return ordinal();
        }
    }

    /** Convenience factory for a solid underline using the page's default foreground and transparent background. */
    public static CompositionUnderline plain(int from, int to, boolean thick) {
        return new CompositionUnderline(from, to, 0, 0, thick, UnderlineStyle.SOLID);
    }
}
