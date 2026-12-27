package io.vlinx.webview.menu;

/**
 * Standard built-in context menu command identifiers, matching CEF's {@code cef_menu_id_t} values.
 *
 * <p>Applications normally do not need to hardcode these constants: {@link ContextMenuItem#text()}
 * already contains the localized label, and returning {@link ContextMenuItem#commandId()} verbatim
 * executes the action. These constants are useful when inspecting or filtering specific built-in
 * items (such as checking whether an item is Copy).
 */
public final class MenuCommands {

    public static final int BACK = 100;
    public static final int FORWARD = 101;
    public static final int RELOAD = 102;
    public static final int RELOAD_NO_CACHE = 103;
    public static final int STOP_LOAD = 104;

    public static final int UNDO = 110;
    public static final int REDO = 111;
    public static final int CUT = 112;
    public static final int COPY = 113;
    public static final int PASTE = 114;
    public static final int PASTE_MATCH_STYLE = 115;
    public static final int DELETE = 116;
    public static final int SELECT_ALL = 117;

    public static final int FIND = 130;
    public static final int PRINT = 131;
    public static final int VIEW_SOURCE = 132;

    /** First command ID for spell-check replacement suggestions (up to five consecutive IDs). */
    public static final int SPELLCHECK_SUGGESTION_FIRST = 200;
    public static final int NO_SPELLING_SUGGESTIONS = 205;
    public static final int ADD_TO_DICTIONARY = 206;

    /** Range of command IDs reserved for custom page-supplied menu items. */
    public static final int CUSTOM_FIRST = 220;
    public static final int CUSTOM_LAST = 250;

    private MenuCommands() {
    }
}
