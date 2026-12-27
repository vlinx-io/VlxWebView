package io.vlinx.webview.menu;

/**
 * Visual and behavioral kind of a context menu item. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.menu.ContextMenuItemType} and maps 1-to-1 to CEF's
 * {@code cef_menu_item_type_t}.
 */
public enum ContextMenuItemType {

    /** Placeholder value; not normally emitted. */
    NONE,
    /** Standard clickable action item. */
    ITEM,
    /** Toggleable item displaying a checkmark when active. */
    CHECKABLE_ITEM,
    /** Mutually exclusive radio item within a group sharing the same {@code groupId}. */
    RADIO_ITEM,
    /** Visual divider line with no label or action. */
    SEPARATOR,
    /** Nested submenu whose entries are listed in {@link ContextMenuItem#items()}. */
    SUB_MENU;

    private static final ContextMenuItemType[] VALUES = values();

    public static ContextMenuItemType fromCode(int code) {
        return code >= 0 && code < VALUES.length ? VALUES[code] : NONE;
    }
}
