package io.vlinx.webview;

import java.awt.event.KeyEvent;

/**
 * Maps Swing key codes to Windows virtual key codes ({@code VK_*}).
 *
 * <p><b>Why this mapping is needed.</b> CEF's {@code CefKeyEvent.windows_key_code} uses Windows
 * virtual key codes <b>uniformly across all three platforms</b>, including macOS. Most Swing
 * {@code KeyEvent.getKeyCode()} constants match directly (letters {@code A..Z} are {@code 0x41..0x5A},
 * digits {@code 0..9} are {@code 0x30..0x39}, and arrows, Home/End, and {@code F1..F12} also match),
 * but over a dozen keys differ -- and several <b>collide directly with unrelated Windows virtual key codes</b>:
 *
 * <table border="1">
 *   <caption>Key-code collisions between Swing and Windows</caption>
 *   <tr><th>Key</th><th>Swing code</th><th>Meaning as a Windows virtual key code</th></tr>
 *   <tr><td>Period .</td><td>0x2E</td><td>VK_DELETE (Delete)</td></tr>
 *   <tr><td>Minus -</td><td>0x2D</td><td>VK_INSERT (Insert)</td></tr>
 *   <tr><td>Slash /</td><td>0x2F</td><td>VK_HELP</td></tr>
 *   <tr><td>Comma ,</td><td>0x2C</td><td>VK_SNAPSHOT (Print Screen)</td></tr>
 *   <tr><td>Open bracket [</td><td>0x5B</td><td>VK_LWIN (Left Windows)</td></tr>
 *   <tr><td>Close bracket ]</td><td>0x5D</td><td>VK_APPS (Context Menu)</td></tr>
 * </table>
 *
 * <p>Plain punctuation typing relies on the character carried by {@code CHAR} events rather than this key code,
 * whereas modifier shortcuts (such as Command/Ctrl combinations) dispatch via the virtual key code and misfire
 * if these collisions are not remapped.
 *
 * <p><b>Unrecognized keys return {@code 0} ({@code VKEY_UNKNOWN}).</b> Character input still works via
 * {@code CHAR} events; the key simply cannot trigger virtual-key shortcuts, which is safer than guessing
 * an unintended virtual key code.
 */
public final class WindowsKeyCodes {

    // Windows virtual key codes that differ from Swing's constants, named explicitly for readability.
    private static final int VK_RETURN = 0x0D;
    private static final int VK_INSERT = 0x2D;
    private static final int VK_DELETE = 0x2E;
    private static final int VK_HELP = 0x2F;
    private static final int VK_LWIN = 0x5B;
    private static final int VK_APPS = 0x5D;
    private static final int VK_SNAPSHOT = 0x2C;
    private static final int VK_OEM_1 = 0xBA;        // ;:
    private static final int VK_OEM_PLUS = 0xBB;     // =+
    private static final int VK_OEM_COMMA = 0xBC;    // ,<
    private static final int VK_OEM_MINUS = 0xBD;    // -_
    private static final int VK_OEM_PERIOD = 0xBE;   // .>
    private static final int VK_OEM_2 = 0xBF;        // /?
    private static final int VK_OEM_3 = 0xC0;        // `~
    private static final int VK_OEM_4 = 0xDB;        // [{
    private static final int VK_OEM_5 = 0xDC;        // \|
    private static final int VK_OEM_6 = 0xDD;        // ]}
    private static final int VK_OEM_7 = 0xDE;        // '"

    private WindowsKeyCodes() {
    }

    /**
     * @param swingKeyCode value from {@link KeyEvent#getKeyCode()}
     * @return corresponding Windows virtual key code, or {@code 0} if unrecognized
     */
    public static int fromSwing(int swingKeyCode) {
        switch (swingKeyCode) {
            // ---- Colliding or offset codes that must be explicitly remapped ----
            case KeyEvent.VK_ENTER:          return VK_RETURN;      // 0x0A -> 0x0D
            case KeyEvent.VK_DELETE:         return VK_DELETE;      // 0x7F -> 0x2E
            case KeyEvent.VK_INSERT:         return VK_INSERT;      // 0x9B -> 0x2D
            case KeyEvent.VK_META:           return VK_LWIN;        // Command key on macOS
            case KeyEvent.VK_CONTEXT_MENU:   return VK_APPS;
            case KeyEvent.VK_PRINTSCREEN:    return VK_SNAPSHOT;
            case KeyEvent.VK_HELP:           return VK_HELP;
            case KeyEvent.VK_SEMICOLON:      return VK_OEM_1;
            case KeyEvent.VK_EQUALS:         return VK_OEM_PLUS;
            case KeyEvent.VK_COMMA:          return VK_OEM_COMMA;
            case KeyEvent.VK_MINUS:          return VK_OEM_MINUS;
            case KeyEvent.VK_PERIOD:         return VK_OEM_PERIOD;
            case KeyEvent.VK_SLASH:          return VK_OEM_2;
            case KeyEvent.VK_BACK_QUOTE:     return VK_OEM_3;       // Same numeric value; listed explicitly with OEM punctuation
            case KeyEvent.VK_OPEN_BRACKET:   return VK_OEM_4;
            case KeyEvent.VK_BACK_SLASH:     return VK_OEM_5;
            case KeyEvent.VK_CLOSE_BRACKET:  return VK_OEM_6;
            case KeyEvent.VK_QUOTE:          return VK_OEM_7;       // Same numeric value; listed explicitly with OEM punctuation

            // ---- Identical numeric codes verified between Swing and Windows ----
            case KeyEvent.VK_BACK_SPACE:
            case KeyEvent.VK_TAB:
            case KeyEvent.VK_CLEAR:
            case KeyEvent.VK_SHIFT:
            case KeyEvent.VK_CONTROL:
            case KeyEvent.VK_ALT:
            case KeyEvent.VK_PAUSE:
            case KeyEvent.VK_CAPS_LOCK:
            case KeyEvent.VK_ESCAPE:
            case KeyEvent.VK_SPACE:
            case KeyEvent.VK_PAGE_UP:
            case KeyEvent.VK_PAGE_DOWN:
            case KeyEvent.VK_END:
            case KeyEvent.VK_HOME:
            case KeyEvent.VK_LEFT:
            case KeyEvent.VK_UP:
            case KeyEvent.VK_RIGHT:
            case KeyEvent.VK_DOWN:
            case KeyEvent.VK_MULTIPLY:
            case KeyEvent.VK_ADD:
            case KeyEvent.VK_SEPARATOR:
            case KeyEvent.VK_SUBTRACT:
            case KeyEvent.VK_DECIMAL:
            case KeyEvent.VK_DIVIDE:
            case KeyEvent.VK_NUM_LOCK:
            case KeyEvent.VK_SCROLL_LOCK:
                return swingKeyCode;

            default:
                break;
        }

        // Contiguous ranges sharing identical values: digits, letters, keypad digits, and F1..F12.
        if (swingKeyCode >= KeyEvent.VK_0 && swingKeyCode <= KeyEvent.VK_9) {
            return swingKeyCode;
        }
        if (swingKeyCode >= KeyEvent.VK_A && swingKeyCode <= KeyEvent.VK_Z) {
            return swingKeyCode;
        }
        if (swingKeyCode >= KeyEvent.VK_NUMPAD0 && swingKeyCode <= KeyEvent.VK_NUMPAD9) {
            return swingKeyCode;
        }
        if (swingKeyCode >= KeyEvent.VK_F1 && swingKeyCode <= KeyEvent.VK_F12) {
            return swingKeyCode;
        }
        // Swing places F13..F24 in the 0xF000 range, whereas Windows numbers them 0x7C..0x87 immediately after F12.
        if (swingKeyCode >= KeyEvent.VK_F13 && swingKeyCode <= KeyEvent.VK_F24) {
            return 0x7C + (swingKeyCode - KeyEvent.VK_F13);
        }
        return 0;
    }
}
