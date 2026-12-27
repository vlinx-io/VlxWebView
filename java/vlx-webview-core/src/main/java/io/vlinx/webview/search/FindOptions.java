package io.vlinx.webview.search;

/**
 * Options for in-page text search. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.search.FindOptions}.
 *
 * @param matchCase      whether matching is case-sensitive
 * @param searchBackward whether to search backward (previous match) instead of forward (next match)
 */
public record FindOptions(boolean matchCase, boolean searchBackward) {

    private static final FindOptions DEFAULTS = new FindOptions(false, false);

    /** Returns default options: case-insensitive, forward search. */
    public static FindOptions defaults() {
        return DEFAULTS;
    }

    public FindOptions withMatchCase(boolean matchCase) {
        return new FindOptions(matchCase, searchBackward);
    }

    public FindOptions withSearchBackward(boolean searchBackward) {
        return new FindOptions(matchCase, searchBackward);
    }

    /** Creates a new builder (defaults to case-insensitive, forward search), matching JxBrowser's API. */
    public static Builder newBuilder() {
        return new Builder();
    }

    /** Returns whether matching is case-sensitive. Alias of {@link #matchCase()} matching JxBrowser's naming. */
    public boolean isMatchCase() {
        return matchCase;
    }

    /** Returns whether searching proceeds backward. Alias of {@link #searchBackward()} matching JxBrowser's naming. */
    public boolean isSearchBackward() {
        return searchBackward;
    }

    /** Mutable builder where each setter mutates and returns {@code this}; not thread-safe. */
    public static final class Builder {
        private boolean matchCase;
        private boolean searchBackward;

        private Builder() {
        }

        public Builder matchCase(boolean value) {
            this.matchCase = value;
            return this;
        }

        public Builder searchBackward(boolean value) {
            this.searchBackward = value;
            return this;
        }

        public FindOptions build() {
            return new FindOptions(matchCase, searchBackward);
        }
    }
}
