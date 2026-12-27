package io.vlinx.webview.ui;

/**
 * CSS absolute font-size keywords ({@code xx-small} through {@code xxx-large}). Used by the
 * {@code fontSize} editing command: {@code document.execCommand('fontSize')} expects an integer
 * level from 1 to 7, returned by {@link #level()}.
 */
public enum AbsoluteFontSize implements FontSize {
    XX_SMALL(1, "xx-small"),
    X_SMALL(2, "x-small"),
    SMALL(3, "small"),
    MEDIUM(4, "medium"),
    LARGE(5, "large"),
    X_LARGE(6, "x-large"),
    XX_LARGE(7, "xx-large"),
    /** HTML font-size levels top out at 7, so {@code xxx-large} maps to level 7 alongside {@code xx-large}. */
    XXX_LARGE(7, "xxx-large");

    private final int level;
    private final String css;

    AbsoluteFontSize(int level, String css) {
        this.level = level;
        this.css = css;
    }

    /** Returns the 1-to-7 font-size level passed to {@code execCommand}. */
    public int level() {
        return level;
    }

    /** Returns the CSS font-size keyword. */
    public String css() {
        return css;
    }

    public static AbsoluteFontSize xxSmall() {
        return XX_SMALL;
    }

    public static AbsoluteFontSize xSmall() {
        return X_SMALL;
    }

    public static AbsoluteFontSize small() {
        return SMALL;
    }

    public static AbsoluteFontSize medium() {
        return MEDIUM;
    }

    public static AbsoluteFontSize large() {
        return LARGE;
    }

    public static AbsoluteFontSize xLarge() {
        return X_LARGE;
    }

    public static AbsoluteFontSize xxLarge() {
        return XX_LARGE;
    }

    public static AbsoluteFontSize xxxLarge() {
        return XXX_LARGE;
    }
}
