package io.vlinx.webview.ime;

/**
 * A half-open character index range {@code [from, to)}.
 *
 * <p>{@link #NONE} represents an unspecified range, mapped on the host side to CEF's sentinel invalid
 * range. Most callers use {@link #NONE} because explicit replacement ranges are primarily used on macOS
 * and rarely required directly.
 */
public record TextRange(int from, int to) {

    /** Sentinel representing no specified text range. */
    public static final TextRange NONE = new TextRange(-1, -1);

    public boolean isNone() {
        return from < 0 || to < 0;
    }
}
