package io.vlinx.webview.search;

import io.vlinx.webview.ui.Rect;

/**
 * Result of an in-page text search. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.search.FindResult}, augmented with the viewport bounds of the active
 * match.
 *
 * <p><b>A single search emits multiple updates.</b> Chromium reports incremental counts as it scans
 * the document, followed by a final update once scanning finishes. The update where
 * {@link #searching()} is {@code false} carries the final result.
 *
 * @param selectedMatch   0-based index of the currently selected match, or {@code -1} if no matches were found (matching JxBrowser)
 * @param numberOfMatches total number of matches, or {@code -1} if no matches were found (matching JxBrowser)
 * @param searching       {@code true} while scanning is still in progress and counts may still change
 * @param selection       bounding rectangle of the active match in viewport logical pixels
 */
public record FindResult(int selectedMatch, int numberOfMatches, boolean searching, Rect selection) {

    /** Returns {@code true} if no matches were found. */
    public boolean isEmpty() {
        return numberOfMatches <= 0;
    }

    /** Returns {@code true} while scanning is still in progress. Alias of {@link #searching()} matching JxBrowser's naming. */
    public boolean isSearching() {
        return searching;
    }

    /** Converts engine values: CEF reports a 1-based active ordinal, and both ordinal and count are 0 when no match is found. */
    static FindResult fromEngine(int activeOrdinal, int count, boolean searching, Rect selection) {
        return count > 0
                ? new FindResult(Math.max(activeOrdinal, 1) - 1, count, searching, selection)
                : new FindResult(-1, -1, searching, selection);
    }
}
