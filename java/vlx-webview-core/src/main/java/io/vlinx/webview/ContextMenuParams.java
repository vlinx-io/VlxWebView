package io.vlinx.webview;

/**
 * Context details describing what was right-clicked inside the page.
 *
 * <p><b>The core layer exposes context menu parameters without rendering a default menu.</b>
 * Because the native host clears CEF's built-in menu model, leaving context menu requests unhandled
 * suppresses the right-click menu; UI toolkits or applications can build custom menus (for example,
 * with {@code JPopupMenu}) from these parameters.
 *
 * <p>Coordinates are in <b>logical pixels (DIP)</b> relative to the top-left corner of the viewport,
 * using the same coordinate space as mouse input events.
 *
 * @param x                           logical X coordinate of the click
 * @param y                           logical Y coordinate of the click
 * @param typeFlags                   bitmask indicating what was clicked; see {@link #isLink()} and related helpers
 * @param linkUrl                     target link URL, or empty if not on a link
 * @param sourceUrl                   media element URL (image, video, audio), or empty if none
 * @param pageUrl                     top-level page URL
 * @param frameUrl                    subframe URL, or empty when inside the main frame
 * @param selectionText               currently selected text, or empty if nothing is selected
 * @param titleText                   element title or alt text ({@code title} / {@code alt} attribute)
 * @param mediaType                   type of clicked media element
 * @param mediaStateFlags             media state bitmask forwarded directly from CEF
 * @param editStateFlags              editable-field capability bitmask (undo, paste, etc.) forwarded directly from CEF
 * @param editable                    whether the click occurred on an editable element
 * @param hasImage                    whether the clicked image element has loaded image content
 * @param misspelledWord              misspelled word under the cursor, or empty if none (requires {@code browser.spellChecker().enable()} on an editable element)
 * @param dictionarySuggestions       up to five spelling suggestions for {@code misspelledWord}, or empty if none
 * @param frame                       the frame where the context menu was invoked
 * @param mainFrame                   whether {@code frame} is the main frame
 * @param frameCharset                character encoding of {@code frame}
 * @param linkText                    visible text of the clicked link
 * @param addToDictionaryMenuItemText localized label for the "Add to dictionary" menu item
 */
public record ContextMenuParams(int x,
                                int y,
                                int typeFlags,
                                String linkUrl,
                                String sourceUrl,
                                String pageUrl,
                                String frameUrl,
                                String selectionText,
                                String titleText,
                                MediaType mediaType,
                                int mediaStateFlags,
                                int editStateFlags,
                                boolean editable,
                                boolean hasImage,
                                String misspelledWord,
                                java.util.List<String> dictionarySuggestions,
                                io.vlinx.webview.frame.Frame frame,
                                boolean mainFrame,
                                String frameCharset,
                                String linkText,
                                String addToDictionaryMenuItemText) {

    public ContextMenuParams {
        dictionarySuggestions = dictionarySuggestions == null
                ? java.util.List.of()
                : java.util.List.copyOf(dictionarySuggestions);
        frameCharset = frameCharset == null ? "" : frameCharset;
        linkText = linkText == null ? "" : linkText;
        addToDictionaryMenuItemText = addToDictionaryMenuItemText == null ? "" : addToDictionaryMenuItemText;
    }

    /** Returns the frame in which the context menu was triggered, if available. */
    public java.util.Optional<io.vlinx.webview.frame.Frame> frameOf() {
        return java.util.Optional.ofNullable(frame);
    }

    public boolean isMainFrame() {
        return mainFrame;
    }

    /**
     * Click coordinates for the target frame. In the main frame this equals {@code (x, y)};
     * for subframes CEF reports viewport coordinates, which are returned here as well.
     */
    public io.vlinx.webview.ui.Point locationInFrame() {
        return io.vlinx.webview.ui.Point.of(x, y);
    }

    /** Returns {@code true} if there is a misspelled word under the cursor. */
    public boolean hasMisspelledWord() {
        return !misspelledWord.isEmpty();
    }

    /** Bit flags in {@link #typeFlags()}, matching CEF's {@code cef_context_menu_type_flags_t}. */
    public static final int TYPE_PAGE = 1;
    public static final int TYPE_FRAME = 1 << 1;
    public static final int TYPE_LINK = 1 << 2;
    public static final int TYPE_MEDIA = 1 << 3;
    public static final int TYPE_SELECTION = 1 << 4;
    public static final int TYPE_EDITABLE = 1 << 5;

    /** Returns {@code true} if the context menu was triggered on a link. */
    public boolean isLink() {
        return (typeFlags & TYPE_LINK) != 0;
    }

    /** Returns {@code true} if the context menu was triggered on an image, video, or audio element. */
    public boolean isMedia() {
        return (typeFlags & TYPE_MEDIA) != 0;
    }

    /** Returns {@code true} if the context menu was triggered over selected text. */
    public boolean hasSelection() {
        return (typeFlags & TYPE_SELECTION) != 0;
    }

    /** Media element categories, matching the ordinal order of CEF's {@code cef_context_menu_media_type_t}. */
    public enum MediaType {
        NONE,
        IMAGE,
        VIDEO,
        AUDIO,
        CANVAS,
        FILE,
        PLUGIN;

        private static final MediaType[] VALUES = values();

        public static MediaType fromCode(int code) {
            return code >= 0 && code < VALUES.length ? VALUES[code] : NONE;
        }
    }
}
