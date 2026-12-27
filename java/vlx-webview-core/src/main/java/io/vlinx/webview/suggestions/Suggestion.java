package io.vlinx.webview.suggestions;

/**
 * A single item in an autofill suggestions popup.
 *
 * @param text          primary display text, such as a person's name or the last four digits of a card
 * @param label         secondary label text, such as an address summary (empty string if absent)
 * @param secondaryText additional text supplied by the engine (empty string in most cases)
 * @param acceptable    whether this item supports an accept action (which may fill a form or open a
 *                      management UI); provided directly by the engine rather than inferred from display text
 */
public record Suggestion(String text, String label, String secondaryText, boolean acceptable) {
}
