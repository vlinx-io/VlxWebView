package io.vlinx.webview.swt;

import io.vlinx.webview.EventModifiers;
import org.eclipse.swt.SWT;

import java.awt.event.KeyEvent;

/**
 * Translates SWT key codes and modifier masks into Swing/AWT virtual key codes and core event
 * modifiers for {@link io.vlinx.webview.KeyTranslation}.
 *
 * <h2>SWT Key Code Encoding</h2>
 *
 * <p>Unlike JavaFX's enum-based key codes, SWT encodes {@code keyCode} in two ranges:
 *
 * <ul>
 *   <li><b>Printable keys</b> report the <b>unmodified ASCII character code</b> -- pressing the A
 *       key reports {@code 'a'} (97), not {@code 'A'} (65).</li>
 *   <li><b>Non-printable / function keys</b> report {@code SWT.KEYCODE_BIT} ({@code 1 << 24}) plus
 *       an ordinal, such as {@code SWT.ARROW_UP} and {@code SWT.F1}.</li>
 * </ul>
 *
 * <p>Digits and most punctuation ASCII values match AWT {@code VK_*} constants directly (for
 * example, {@code VK_SEMICOLON} is {@code 0x3B}, matching {@code ';'}). Explicit conversions are
 * needed for:
 *
 * <ul>
 *   <li>Lowercase letters: shifted up to uppercase {@code VK_A}..{@code VK_Z}.</li>
 *   <li>Single quote and backtick: AWT uses {@code 0xDE} and {@code 0xC0} rather than ASCII.</li>
 *   <li>Enter: SWT reports {@code CR} (13), whereas AWT {@code VK_ENTER} is 10.</li>
 *   <li>Function keys, numpad keys, and modifier keys: mapped explicitly.</li>
 * </ul>
 *
 * <h2>Does Importing {@code java.awt.event.KeyEvent} Initialize AWT?</h2>
 *
 * <p><b>No.</b> {@code KeyEvent.VK_*} and {@code KeyEvent.CHAR_UNDEFINED} are compile-time
 * {@code static final} primitive constants inlined directly into bytecode by {@code javac};
 * {@code java.awt.event.KeyEvent} is never loaded at runtime. This matters on macOS where SWT runs
 * with {@code -XstartOnFirstThread}, under which starting the AWT windowing toolkit would deadlock
 * or crash.
 */
final class SwtKeys {

    /** Compile-time constant {@code KeyEvent.CHAR_UNDEFINED} indicating no associated character. */
    static final char CHAR_UNDEFINED = KeyEvent.CHAR_UNDEFINED;

    private SwtKeys() {
    }

    /**
     * @param swtKeyCode {@code org.eclipse.swt.events.KeyEvent.keyCode}
     * @return corresponding AWT/Swing virtual key code, or {@code 0} if unrecognized
     */
    static int toSwingKeyCode(int swtKeyCode) {
        // ---- Printable range ----
        if (swtKeyCode >= 'a' && swtKeyCode <= 'z') {
            return KeyEvent.VK_A + (swtKeyCode - 'a');
        }
        if (swtKeyCode >= 'A' && swtKeyCode <= 'Z') {
            return swtKeyCode;   // Uppercase ASCII matches AWT VK_A..VK_Z
        }
        if (swtKeyCode >= '0' && swtKeyCode <= '9') {
            return swtKeyCode;
        }
        switch (swtKeyCode) {
            // Listed explicitly to document verified ASCII == AWT VK_* mappings.
            case ';': return KeyEvent.VK_SEMICOLON;
            case '=': return KeyEvent.VK_EQUALS;
            case ',': return KeyEvent.VK_COMMA;
            case '-': return KeyEvent.VK_MINUS;
            case '.': return KeyEvent.VK_PERIOD;
            case '/': return KeyEvent.VK_SLASH;
            case '[': return KeyEvent.VK_OPEN_BRACKET;
            case '\\': return KeyEvent.VK_BACK_SLASH;
            case ']': return KeyEvent.VK_CLOSE_BRACKET;
            case ' ': return KeyEvent.VK_SPACE;
            // AWT uses non-ASCII virtual key codes for quote and backquote.
            case '\'': return KeyEvent.VK_QUOTE;
            case '`': return KeyEvent.VK_BACK_QUOTE;

            // ---- Control characters ----
            case SWT.BS: return KeyEvent.VK_BACK_SPACE;
            case SWT.TAB: return KeyEvent.VK_TAB;
            case SWT.ESC: return KeyEvent.VK_ESCAPE;
            case SWT.DEL: return KeyEvent.VK_DELETE;
            // SWT reports CR (13) for Return; AWT VK_ENTER is 10.
            case SWT.CR: return KeyEvent.VK_ENTER;

            // ---- Navigation keys ----
            case SWT.ARROW_UP: return KeyEvent.VK_UP;
            case SWT.ARROW_DOWN: return KeyEvent.VK_DOWN;
            case SWT.ARROW_LEFT: return KeyEvent.VK_LEFT;
            case SWT.ARROW_RIGHT: return KeyEvent.VK_RIGHT;
            case SWT.PAGE_UP: return KeyEvent.VK_PAGE_UP;
            case SWT.PAGE_DOWN: return KeyEvent.VK_PAGE_DOWN;
            case SWT.HOME: return KeyEvent.VK_HOME;
            case SWT.END: return KeyEvent.VK_END;
            case SWT.INSERT: return KeyEvent.VK_INSERT;

            // ---- Numpad ----
            case SWT.KEYPAD_MULTIPLY: return KeyEvent.VK_MULTIPLY;
            case SWT.KEYPAD_ADD: return KeyEvent.VK_ADD;
            case SWT.KEYPAD_SUBTRACT: return KeyEvent.VK_SUBTRACT;
            case SWT.KEYPAD_DECIMAL: return KeyEvent.VK_DECIMAL;
            case SWT.KEYPAD_DIVIDE: return KeyEvent.VK_DIVIDE;
            case SWT.KEYPAD_EQUAL: return KeyEvent.VK_EQUALS;
            case SWT.KEYPAD_CR: return KeyEvent.VK_ENTER;

            // ---- Lock and miscellaneous keys ----
            case SWT.CAPS_LOCK: return KeyEvent.VK_CAPS_LOCK;
            case SWT.NUM_LOCK: return KeyEvent.VK_NUM_LOCK;
            case SWT.SCROLL_LOCK: return KeyEvent.VK_SCROLL_LOCK;
            case SWT.PAUSE: return KeyEvent.VK_PAUSE;
            case SWT.BREAK: return KeyEvent.VK_PAUSE;
            case SWT.PRINT_SCREEN: return KeyEvent.VK_PRINTSCREEN;
            case SWT.HELP: return KeyEvent.VK_HELP;

            // ---- Modifier keys (SWT uses modifier mask constants as keyCodes) ----
            case SWT.SHIFT: return KeyEvent.VK_SHIFT;
            case SWT.CTRL: return KeyEvent.VK_CONTROL;
            case SWT.ALT: return KeyEvent.VK_ALT;
            case SWT.COMMAND: return KeyEvent.VK_META;

            default: break;
        }
        if (swtKeyCode >= SWT.F1 && swtKeyCode <= SWT.F12) {
            return KeyEvent.VK_F1 + (swtKeyCode - SWT.F1);
        }
        // AWT places F13+ in the 0xF000 range, whereas SWT's F1-F19 are contiguous.
        if (swtKeyCode >= SWT.F13 && swtKeyCode <= SWT.F19) {
            return KeyEvent.VK_F13 + (swtKeyCode - SWT.F13);
        }
        if (swtKeyCode >= SWT.KEYPAD_0 && swtKeyCode <= SWT.KEYPAD_9) {
            return KeyEvent.VK_NUMPAD0 + (swtKeyCode - SWT.KEYPAD_0);
        }
        return 0;
    }

    /**
     * Converts SWT keyboard modifier flags and held mouse button masks into core {@link EventModifiers}.
     *
     * <p>On macOS, Command is {@link SWT#COMMAND} and Control is {@link SWT#CTRL}. Do not use
     * {@code SWT.MOD1} (which aliases COMMAND on macOS and CTRL elsewhere), because we need the
     * actual physical modifier key pressed.
     */
    static int modifiersOf(int stateMask) {
        int modifiers = EventModifiers.NONE;
        if ((stateMask & SWT.SHIFT) != 0) {
            modifiers |= EventModifiers.SHIFT;
        }
        if ((stateMask & SWT.CTRL) != 0) {
            modifiers |= EventModifiers.CONTROL;
        }
        if ((stateMask & SWT.ALT) != 0) {
            modifiers |= EventModifiers.ALT;
        }
        if ((stateMask & SWT.COMMAND) != 0) {
            modifiers |= EventModifiers.COMMAND;
        }
        if ((stateMask & SWT.BUTTON1) != 0) {
            modifiers |= EventModifiers.LEFT_BUTTON_DOWN;
        }
        if ((stateMask & SWT.BUTTON2) != 0) {
            modifiers |= EventModifiers.MIDDLE_BUTTON_DOWN;
        }
        if ((stateMask & SWT.BUTTON3) != 0) {
            modifiers |= EventModifiers.RIGHT_BUTTON_DOWN;
        }
        return modifiers;
    }

    /** SWT MouseDown/MouseUp carry the pre-event button stateMask; apply the button transition before forwarding. */
    static int modifiersAfterButtonChange(int stateMask, int button, boolean pressed) {
        int modifiers = modifiersOf(stateMask);
        int changed = switch (button) {
            case 1 -> EventModifiers.LEFT_BUTTON_DOWN;
            case 2 -> EventModifiers.MIDDLE_BUTTON_DOWN;
            case 3 -> EventModifiers.RIGHT_BUTTON_DOWN;
            default -> EventModifiers.NONE;
        };
        return pressed ? modifiers | changed : modifiers & ~changed;
    }
}
