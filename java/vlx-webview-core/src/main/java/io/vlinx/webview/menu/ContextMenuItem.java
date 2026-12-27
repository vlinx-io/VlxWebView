package io.vlinx.webview.menu;

import java.util.List;

/**
 * A single item in a context menu. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.menu.ContextMenuItem}, augmented with {@code commandId} for
 * reporting user selections back to the engine.
 *
 * @param commandId command identifier to pass to {@link MenuChoice#select(int)} when selected so
 *                  the engine executes the action; see {@link MenuCommands} for standard IDs
 * @param text      display label localized to the engine's UI locale with mnemonic markers stripped
 * @param rawText   raw label from the engine where {@code &} denotes a mnemonic accelerator (e.g.,
 *                  {@code "&Copy"} underlines {@code C}); use this when rendering underlined mnemonics
 * @param type      visual/interactive kind of menu item
 * @param enabled   whether the item can be activated
 * @param checked   whether the item is checked (meaningful only for checkable and radio items)
 * @param visible   whether the item should be displayed (the engine occasionally retains hidden items)
 * @param items     child items if this item is a submenu, or an empty list otherwise
 */
public record ContextMenuItem(int commandId, String text, String rawText,
                              ContextMenuItemType type,
                              boolean enabled, boolean checked, boolean visible,
                              List<ContextMenuItem> items) {

    public ContextMenuItem {
        items = List.copyOf(items);
    }

    /**
     * Creates a menu item from the engine's raw label, stripping mnemonic markers for {@link #text()}.
     *
     * <p>The engine uses Windows-style mnemonics: {@code "&Copy"} marks {@code C} as the mnemonic
     * key, while {@code "&&"} represents a literal {@code &}.
     */
    public static ContextMenuItem of(int commandId, String rawText, ContextMenuItemType type,
                                     boolean enabled, boolean checked, boolean visible,
                                     List<ContextMenuItem> items) {
        return new ContextMenuItem(stripMnemonic(rawText), commandId, rawText, type, enabled,
                checked, visible, items);
    }

    private ContextMenuItem(String text, int commandId, String rawText,
                            ContextMenuItemType type, boolean enabled, boolean checked,
                            boolean visible, List<ContextMenuItem> items) {
        this(commandId, text, rawText, type, enabled, checked, visible, items);
    }

    private static String stripMnemonic(String raw) {
        if (raw.indexOf('&') < 0) {
            return raw;
        }
        StringBuilder cleaned = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '&') {
                if (i + 1 < raw.length() && raw.charAt(i + 1) == '&') {
                    cleaned.append('&');
                    i++;
                }
                continue;
            }
            cleaned.append(c);
        }
        return cleaned.toString();
    }

    /** Returns whether this item is enabled. Alias for {@link #enabled()} matching JxBrowser's API. */
    public boolean isEnabled() {
        return enabled;
    }

    /** Returns whether this item is checked. Alias for {@link #checked()} matching JxBrowser's API. */
    public boolean isChecked() {
        return checked;
    }

    /** Returns whether this item is a horizontal separator line rather than a text item. */
    public boolean isSeparator() {
        return type == ContextMenuItemType.SEPARATOR;
    }
}
