package io.vlinx.webview.menu;

/**
 * Represents the user's outcome on a context menu.
 */
public final class MenuChoice {

    private static final MenuChoice CANCEL = new MenuChoice(-1, 0);

    private final int commandId;
    private final int modifiers;

    private MenuChoice(int commandId, int modifiers) {
        this.commandId = commandId;
        this.modifiers = modifiers;
    }

    /** Selects an item by its {@link ContextMenuItem#commandId()}. */
    public static MenuChoice select(int commandId) {
        return new MenuChoice(commandId, 0);
    }

    /**
     * Selects an item along with active keyboard/mouse modifier flags.
     *
     * <p>Modifiers influence certain built-in commands (for example, holding Shift while clicking
     * "Open Link in New Window"). Use bit flags from {@link io.vlinx.webview.EventModifiers}.
     */
    public static MenuChoice select(int commandId, int modifiers) {
        return new MenuChoice(commandId, modifiers);
    }

    /** Dismisses the menu without selecting any item (e.g., clicking outside or pressing Esc). */
    public static MenuChoice cancel() {
        return CANCEL;
    }

    public int commandId() {
        return commandId;
    }

    public int modifiers() {
        return modifiers;
    }
}
