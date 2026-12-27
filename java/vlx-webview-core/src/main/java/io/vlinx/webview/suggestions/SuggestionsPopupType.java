package io.vlinx.webview.suggestions;

/**
 * Category of an autofill suggestions popup. Constants and numeric IDs match JxBrowser's
 * protobuf-generated {@code com.teamdev.jxbrowser.suggestions.SuggestionsPopupType}, including
 * {@link #getNumber()} and {@link #forNumber(int)}.
 *
 * <p>Currently the engine does not expose this category separately in suggestion events.
 */
public enum SuggestionsPopupType {
    SUGGESTIONS_POPUP_TYPE_UNSPECIFIED(0),
    SUGGESTIONS_POPUP_TYPE_UNKNOWN(1),
    PASSWORDS(2),
    ADDRESSES(3),
    SIMPLE_VALUES(4),
    CREDIT_CARDS(5),
    /** Unknown numeric value added in a newer version. */
    UNRECOGNIZED(-1);

    private final int number;

    SuggestionsPopupType(int number) {
        this.number = number;
    }

    /**
     * Returns the numeric wire value of this enum constant.
     *
     * @throws IllegalArgumentException if called on {@link #UNRECOGNIZED} (matching protobuf semantics)
     */
    public int getNumber() {
        if (this == UNRECOGNIZED) throw new IllegalArgumentException("Can't get the number of an unknown enum value.");
        return number;
    }

    /** Looks up a constant by its numeric value, returning {@code null} if unknown. */
    public static SuggestionsPopupType forNumber(int number) {
        for (SuggestionsPopupType type : values()) {
            if (type != UNRECOGNIZED && type.number == number) return type;
        }
        return null;
    }

    /**
     * Alias of {@link #forNumber(int)}.
     *
     * @deprecated Use {@link #forNumber(int)} (matching protobuf-generated code).
     */
    @Deprecated
    public static SuggestionsPopupType valueOf(int number) {
        return forNumber(number);
    }
}
