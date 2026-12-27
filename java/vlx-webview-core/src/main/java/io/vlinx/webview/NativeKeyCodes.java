package io.vlinx.webview;

import java.awt.event.KeyEvent;

/**
 * Maps Swing key codes to platform-specific native key codes ({@code CefKeyEvent.native_key_code},
 * which corresponds to {@code NSEvent.keyCode} on macOS).
 *
 * <h2>Why native key codes are required</h2>
 *
 * <p>Passing {@code 0} for {@code native_key_code} does not work on macOS and fails subtly:
 * alphanumeric characters still type via {@code CHAR} events, but Backspace, arrow keys, Home/End,
 * Tab, and Command shortcuts become completely unresponsive.
 *
 * <p>The reason is that {@code 0} on macOS is not "unset" -- <b>{@code 0x00} is the physical key code
 * for {@code A} ({@code kVK_ANSI_A})</b>. On macOS, CEF derives {@code KeyboardEvent.code} from
 * {@code native_key_code} and then derives {@code KeyboardEvent.key} from {@code code}. Passing {@code 0}
 * makes every key report {@code code="KeyA"} and {@code key="Unidentified"}, causing Blink's key-driven
 * editing and navigation handlers (Tab, arrow keys, etc.) to fail completely.
 *
 * <p>Fortunately, macOS virtual key codes are numbered by <b>physical ANSI key position</b> independently
 * of keyboard layout or system locale, so a fixed ANSI lookup table is sufficient.
 *
 * <h2>Return value for unrecognized keys</h2>
 *
 * <p>Windows and Linux conventions differ; see {@link #windowsFromSwing(int)} and
 * {@link #linuxFromSwing(int)}. On macOS, unrecognized keys return {@link #UNKNOWN} ({@code 0xFFFF}),
 * which lies outside macOS's valid {@code 0x00..0x7F} key-code range so Chromium maps it to an empty
 * {@code code} string rather than falsely reporting {@code KeyA}.
 */
public final class NativeKeyCodes {

    /** Sentinel for unrecognized keys on macOS; outside valid macOS key codes so Chromium maps it to no DOM code. */
    public static final int UNKNOWN = 0xFFFF;

    private static final String OS_NAME = System.getProperty("os.name", "").toLowerCase();
    private static final boolean ON_MAC = OS_NAME.contains("mac");
    private static final boolean ON_WINDOWS = OS_NAME.contains("win");
    private static final boolean ON_LINUX = OS_NAME.contains("linux");

    /**
     * Letter keys A..Z on macOS, ordered by physical ANSI keyboard position rather than alphabetically.
     */
    private static final int[] LETTERS = {
            0x00, 0x0B, 0x08, 0x02, 0x0E, 0x03, 0x05, 0x04, 0x22, 0x26,   // A B C D E F G H I J
            0x28, 0x25, 0x2E, 0x2D, 0x1F, 0x23, 0x0C, 0x0F, 0x01, 0x11,   // K L M N O P Q R S T
            0x20, 0x09, 0x0D, 0x07, 0x10, 0x06,                           // U V W X Y Z
    };

    /** Main-row digit keys 0..9 on macOS. */
    private static final int[] DIGITS = {
            0x1D, 0x12, 0x13, 0x14, 0x15, 0x17, 0x16, 0x1A, 0x1C, 0x19,
    };

    /** Numeric keypad digits 0..9 on macOS. */
    private static final int[] KEYPAD_DIGITS = {
            0x52, 0x53, 0x54, 0x55, 0x56, 0x57, 0x58, 0x59, 0x5B, 0x5C,
    };

    /** Function keys F1..F12 on macOS (non-sequential: F5 is 0x60 while F1 is 0x7A). */
    private static final int[] FUNCTION_KEYS = {
            0x7A, 0x78, 0x63, 0x76, 0x60, 0x61, 0x62, 0x64, 0x65, 0x6D, 0x67, 0x6F,
    };

    /** F13-F20 from Carbon Events.h; F21-F24 have no macOS native key codes. */
    private static final int[] HIGH_MAC_FUNCTION_KEYS = {
            0x69, 0x6B, 0x71, 0x6A, 0x40, 0x4F, 0x50, 0x5A,
            UNKNOWN, UNKNOWN, UNKNOWN, UNKNOWN,
    };

    private NativeKeyCodes() {
    }

    /**
     * Converts a Windows virtual key code ({@code ui.KeyCode#number()}) to the current platform's native key code
     * by mapping through Swing key codes. Letters, digits, F1..F12, and arrow keys share identical numeric values;
     * remaining keys are translated via the switch table, returning {@link #UNKNOWN} when unrecognized.
     */
    public static int fromWindowsVirtualKey(int vk) {
        int swing = switch (vk) {
            case 0x0D -> java.awt.event.KeyEvent.VK_ENTER;
            case 0x2D -> java.awt.event.KeyEvent.VK_INSERT;
            case 0x2E -> java.awt.event.KeyEvent.VK_DELETE;
            case 0x5B, 0x5C -> java.awt.event.KeyEvent.VK_META;
            case 0x5D -> java.awt.event.KeyEvent.VK_CONTEXT_MENU;
            case 0xBA -> java.awt.event.KeyEvent.VK_SEMICOLON;
            case 0xBB -> java.awt.event.KeyEvent.VK_EQUALS;
            case 0xBC -> java.awt.event.KeyEvent.VK_COMMA;
            case 0xBD -> java.awt.event.KeyEvent.VK_MINUS;
            case 0xBE -> java.awt.event.KeyEvent.VK_PERIOD;
            case 0xBF -> java.awt.event.KeyEvent.VK_SLASH;
            case 0xC0 -> java.awt.event.KeyEvent.VK_BACK_QUOTE;
            case 0xDB -> java.awt.event.KeyEvent.VK_OPEN_BRACKET;
            case 0xDC -> java.awt.event.KeyEvent.VK_BACK_SLASH;
            case 0xDD -> java.awt.event.KeyEvent.VK_CLOSE_BRACKET;
            case 0xDE -> java.awt.event.KeyEvent.VK_QUOTE;
            default -> {
                boolean same = vk == 0x08 || vk == 0x09 || (vk >= 0x10 && vk <= 0x14) || vk == 0x1B
                        || (vk >= 0x20 && vk <= 0x28) || (vk >= 0x30 && vk <= 0x39) || (vk >= 0x41 && vk <= 0x5A)
                        || (vk >= 0x60 && vk <= 0x6F) || (vk >= 0x70 && vk <= 0x7B) || vk == 0x90 || vk == 0x91;
                yield same ? vk : -1;
            }
        };
        return swing < 0 ? UNKNOWN : fromSwing(swing);
    }

    /**
     * Same as {@link #fromWindowsVirtualKey(int)}, additionally distinguishing right-hand modifiers and keypad keys:
     * right Shift, Ctrl, Alt/Option, Win/Command, and Numpad Enter each have distinct native key codes across all
     * three platforms so {@code KeyboardEvent.code} and {@code KeyboardEvent.location} reflect the exact physical key.
     */
    public static int fromWindowsVirtualKey(int vk, boolean right, boolean keypad) {
        if (right) {
            int code = switch (vk) {
                case 0x10 -> ON_MAC ? 0x3C : ON_WINDOWS ? 0x36 : 62;      // RightShift
                case 0x11 -> ON_MAC ? 0x3E : ON_WINDOWS ? 0xE01D : 105;   // RightControl
                case 0x12 -> ON_MAC ? 0x3D : ON_WINDOWS ? 0xE038 : 108;   // RightAlt / RightOption
                case 0x5B, 0x5C -> ON_MAC ? 0x36 : ON_WINDOWS ? 0xE05C : 134;  // RightMeta / RightCommand
                default -> -1;
            };
            if (code >= 0) return code;
        }
        if (keypad && vk == 0x0D) {
            return ON_MAC ? 0x4C : ON_WINDOWS ? 0xE01C : 104;           // NumpadEnter
        }
        return fromWindowsVirtualKey(vk);
    }

    /**
     * @param swingKeyCode value from {@link KeyEvent#getKeyCode()}
     * @return native key code for the current platform, or {@link #UNKNOWN} / {@code 0} when unrecognized
     */
    public static int fromSwing(int swingKeyCode) {
        if (ON_MAC) {
            return macFromSwing(swingKeyCode);
        }
        if (ON_WINDOWS) {
            return windowsFromSwing(swingKeyCode);
        }
        if (ON_LINUX) {
            return linuxFromSwing(swingKeyCode);
        }
        return UNKNOWN;
    }

    /**
     * Linux key-code mapping.
     *
     * <p>On Linux, CEF looks up {@code native_key_code} directly in Chromium's keymap table
     * ({@code TranslateUiKeyEvent} in {@code browser_platform_delegate_native_linux.cc}), where the Linux
     * column stores <b>X11 hardware keycodes</b> (Linux kernel {@code evdev} keycode + 8). Because {@code evdev}
     * keycodes on the main alphanumeric block match PC Set 1 scan codes (e.g. {@code KEY_A = 30 == 0x1E}),
     * we reuse the Windows scan-code table, translate {@code 0xE0}-prefixed extended keys separately, and add 8.
     * Unrecognized keys return {@code 0}.
     */
    static int linuxFromSwing(int swingKeyCode) {
        if (swingKeyCode >= KeyEvent.VK_F13 && swingKeyCode <= KeyEvent.VK_F24) {
            // KEY_F13=183 through KEY_F24=194; cannot reuse Windows scan codes for this range.
            return 183 + 8 + (swingKeyCode - KeyEvent.VK_F13);
        }
        int scanCode = windowsScanCode(swingKeyCode);
        if (scanCode == 0) {
            return 0;
        }
        int evdev = (scanCode & 0xE000) != 0 ? evdevForExtended(scanCode & 0xFF) : scanCode;
        return evdev == 0 ? 0 : evdev + 8;
    }

    /** Maps {@code 0xE0}-prefixed PC scan codes to Linux kernel {@code evdev} keycodes. */
    private static int evdevForExtended(int scanCode) {
        switch (scanCode) {
            case 0x52: return 110;   // KEY_INSERT
            case 0x53: return 111;   // KEY_DELETE
            case 0x47: return 102;   // KEY_HOME
            case 0x4F: return 107;   // KEY_END
            case 0x49: return 104;   // KEY_PAGEUP
            case 0x51: return 109;   // KEY_PAGEDOWN
            case 0x48: return 103;   // KEY_UP
            case 0x4B: return 105;   // KEY_LEFT
            case 0x50: return 108;   // KEY_DOWN
            case 0x4D: return 106;   // KEY_RIGHT
            case 0x37: return 99;    // KEY_SYSRQ (PrintScreen)
            case 0x5D: return 127;   // KEY_COMPOSE (ContextMenu)
            case 0x5B: return 125;   // KEY_LEFTMETA
            case 0x5C: return 126;   // KEY_RIGHTMETA
            case 0x1D: return 97;    // KEY_RIGHTCTRL
            case 0x38: return 100;   // KEY_RIGHTALT
            case 0x1C: return 96;    // KEY_KPENTER
            case 0x35: return 98;    // KEY_KPSLASH
            default:   return 0;
        }
    }

    /**
     * Windows key-code mapping.
     *
     * <p>In off-screen mode on Windows, CEF passes {@code native_key_code} directly to Chromium's scan-code
     * converter ({@code KeycodeConverter::NativeKeycodeToDomCode} via {@code TranslateUiKeyEvent} in
     * {@code browser_platform_delegate_native_win.cc}) to compute {@code KeyboardEvent.code}. This field must
     * therefore hold the <b>raw PC Set 1 scan code</b> with a {@code 0xE000} prefix for extended keys (arrows,
     * Right Ctrl, Numpad Enter, etc.), <b>not</b> a packed {@code WM_KEYDOWN} {@code lParam}. Meanwhile,
     * {@code key} and {@code keyCode} are derived from {@code windows_key_code}.
     *
     * <p>PC/AT Set 1 scan codes are numbered by physical key position independently of layout or locale.
     * Unrecognized keys return {@code 0}, yielding an empty {@code code} while preserving {@code key}.
     */
    static int windowsFromSwing(int swingKeyCode) {
        return windowsScanCode(swingKeyCode);
    }

    /** Scan codes for letters A..Z ordered by physical QWERTY position. */
    private static final int[] WINDOWS_LETTERS = {
            0x1E, 0x30, 0x2E, 0x20, 0x12, 0x21, 0x22, 0x23, 0x17, 0x24,   // A B C D E F G H I J
            0x25, 0x26, 0x32, 0x31, 0x18, 0x19, 0x10, 0x13, 0x1F, 0x14,   // K L M N O P Q R S T
            0x16, 0x2F, 0x11, 0x2D, 0x15, 0x2C,                           // U V W X Y Z
    };

    /** Scan codes for main-row digits 0..9 (1..9 are contiguous; 0 follows 9). */
    private static final int[] WINDOWS_DIGITS = {
            0x0B, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09, 0x0A,
    };

    /** Scan codes for numeric keypad digits 0..9. */
    private static final int[] WINDOWS_KEYPAD_DIGITS = {
            0x52, 0x4F, 0x50, 0x51, 0x4B, 0x4C, 0x4D, 0x47, 0x48, 0x49,
    };

    /** Scan codes for F1..F12 (F1..F10 are contiguous; F11 and F12 are in a separate range). */
    private static final int[] WINDOWS_FUNCTION_KEYS = {
            0x3B, 0x3C, 0x3D, 0x3E, 0x3F, 0x40, 0x41, 0x42, 0x43, 0x44, 0x57, 0x58,
    };

    /** Scan codes for F13..F24 from Chromium 151 dom_code_data.inc (F24 uses 0x76). */
    private static final int[] HIGH_WINDOWS_FUNCTION_KEYS = {
            0x64, 0x65, 0x66, 0x67, 0x68, 0x69, 0x6A, 0x6B, 0x6C, 0x6D, 0x6E, 0x76,
    };

    /** Returns the Windows scan code (with 0xE000 prefix for extended keys), or 0 if unrecognized. */
    private static int windowsScanCode(int swingKeyCode) {
        if (swingKeyCode >= KeyEvent.VK_A && swingKeyCode <= KeyEvent.VK_Z) {
            return WINDOWS_LETTERS[swingKeyCode - KeyEvent.VK_A];
        }
        if (swingKeyCode >= KeyEvent.VK_0 && swingKeyCode <= KeyEvent.VK_9) {
            return WINDOWS_DIGITS[swingKeyCode - KeyEvent.VK_0];
        }
        if (swingKeyCode >= KeyEvent.VK_NUMPAD0 && swingKeyCode <= KeyEvent.VK_NUMPAD9) {
            return WINDOWS_KEYPAD_DIGITS[swingKeyCode - KeyEvent.VK_NUMPAD0];
        }
        if (swingKeyCode >= KeyEvent.VK_F1 && swingKeyCode <= KeyEvent.VK_F12) {
            return WINDOWS_FUNCTION_KEYS[swingKeyCode - KeyEvent.VK_F1];
        }
        if (swingKeyCode >= KeyEvent.VK_F13 && swingKeyCode <= KeyEvent.VK_F24) {
            return HIGH_WINDOWS_FUNCTION_KEYS[swingKeyCode - KeyEvent.VK_F13];
        }
        switch (swingKeyCode) {
            // Editing and navigation
            case KeyEvent.VK_ESCAPE:         return 0x01;
            case KeyEvent.VK_BACK_SPACE:     return 0x0E;
            case KeyEvent.VK_TAB:            return 0x0F;
            case KeyEvent.VK_ENTER:          return 0x1C;
            case KeyEvent.VK_SPACE:          return 0x39;
            case KeyEvent.VK_INSERT:         return 0xE052;
            case KeyEvent.VK_DELETE:         return 0xE053;
            case KeyEvent.VK_HOME:           return 0xE047;
            case KeyEvent.VK_END:            return 0xE04F;
            case KeyEvent.VK_PAGE_UP:        return 0xE049;
            case KeyEvent.VK_PAGE_DOWN:      return 0xE051;
            case KeyEvent.VK_UP:             return 0xE048;
            case KeyEvent.VK_LEFT:           return 0xE04B;
            case KeyEvent.VK_DOWN:           return 0xE050;
            case KeyEvent.VK_RIGHT:          return 0xE04D;
            case KeyEvent.VK_PRINTSCREEN:    return 0xE037;
            case KeyEvent.VK_PAUSE:          return 0x45;   // Shares base code with NumLock (distinguished by E1 prefix on hardware)
            case KeyEvent.VK_CONTEXT_MENU:   return 0xE05D;

            // Modifiers (defaulting to left-hand variants when Swing key codes lack location info)
            case KeyEvent.VK_SHIFT:          return 0x2A;
            case KeyEvent.VK_CONTROL:        return 0x1D;
            case KeyEvent.VK_ALT:            return 0x38;
            case KeyEvent.VK_WINDOWS:        return 0xE05B;
            case KeyEvent.VK_META:           return 0xE05B;
            case KeyEvent.VK_CAPS_LOCK:      return 0x3A;
            case KeyEvent.VK_NUM_LOCK:       return 0x45;
            case KeyEvent.VK_SCROLL_LOCK:    return 0x46;

            // Punctuation
            case KeyEvent.VK_MINUS:          return 0x0C;
            case KeyEvent.VK_EQUALS:         return 0x0D;
            case KeyEvent.VK_OPEN_BRACKET:   return 0x1A;
            case KeyEvent.VK_CLOSE_BRACKET:  return 0x1B;
            case KeyEvent.VK_SEMICOLON:      return 0x27;
            case KeyEvent.VK_QUOTE:          return 0x28;
            case KeyEvent.VK_BACK_QUOTE:     return 0x29;
            case KeyEvent.VK_BACK_SLASH:     return 0x2B;
            case KeyEvent.VK_COMMA:          return 0x33;
            case KeyEvent.VK_PERIOD:         return 0x34;
            case KeyEvent.VK_SLASH:          return 0x35;

            // Numeric keypad operators
            case KeyEvent.VK_MULTIPLY:       return 0x37;
            case KeyEvent.VK_SUBTRACT:       return 0x4A;
            case KeyEvent.VK_ADD:            return 0x4E;
            case KeyEvent.VK_DECIMAL:        return 0x53;
            case KeyEvent.VK_DIVIDE:         return 0xE035;
            default:                         return 0;
        }
    }

    /** macOS native key-code lookup table. */
    static int macFromSwing(int swingKeyCode) {
        if (swingKeyCode >= KeyEvent.VK_A && swingKeyCode <= KeyEvent.VK_Z) {
            return LETTERS[swingKeyCode - KeyEvent.VK_A];
        }
        if (swingKeyCode >= KeyEvent.VK_0 && swingKeyCode <= KeyEvent.VK_9) {
            return DIGITS[swingKeyCode - KeyEvent.VK_0];
        }
        if (swingKeyCode >= KeyEvent.VK_NUMPAD0 && swingKeyCode <= KeyEvent.VK_NUMPAD9) {
            return KEYPAD_DIGITS[swingKeyCode - KeyEvent.VK_NUMPAD0];
        }
        if (swingKeyCode >= KeyEvent.VK_F1 && swingKeyCode <= KeyEvent.VK_F12) {
            return FUNCTION_KEYS[swingKeyCode - KeyEvent.VK_F1];
        }
        if (swingKeyCode >= KeyEvent.VK_F13 && swingKeyCode <= KeyEvent.VK_F24) {
            return HIGH_MAC_FUNCTION_KEYS[swingKeyCode - KeyEvent.VK_F13];
        }
        switch (swingKeyCode) {
            // Editing and navigation
            case KeyEvent.VK_ENTER:          return 0x24;   // kVK_Return
            case KeyEvent.VK_TAB:            return 0x30;
            case KeyEvent.VK_SPACE:          return 0x31;
            case KeyEvent.VK_BACK_SPACE:     return 0x33;   // kVK_Delete (Backspace on macOS)
            case KeyEvent.VK_ESCAPE:         return 0x35;
            case KeyEvent.VK_DELETE:         return 0x75;   // kVK_ForwardDelete
            case KeyEvent.VK_HOME:           return 0x73;
            case KeyEvent.VK_END:            return 0x77;
            case KeyEvent.VK_PAGE_UP:        return 0x74;
            case KeyEvent.VK_PAGE_DOWN:      return 0x79;
            case KeyEvent.VK_LEFT:           return 0x7B;
            case KeyEvent.VK_RIGHT:          return 0x7C;
            case KeyEvent.VK_DOWN:           return 0x7D;
            case KeyEvent.VK_UP:             return 0x7E;
            case KeyEvent.VK_HELP:           return 0x72;

            // Modifiers (macOS numbers left and right separately; default to left when Swing key codes lack location info)
            case KeyEvent.VK_META:           return 0x37;   // Command
            case KeyEvent.VK_SHIFT:          return 0x38;
            case KeyEvent.VK_CAPS_LOCK:      return 0x39;
            case KeyEvent.VK_ALT:            return 0x3A;   // Option
            case KeyEvent.VK_CONTROL:        return 0x3B;

            // Punctuation
            case KeyEvent.VK_EQUALS:         return 0x18;
            case KeyEvent.VK_MINUS:          return 0x1B;
            case KeyEvent.VK_CLOSE_BRACKET:  return 0x1E;
            case KeyEvent.VK_OPEN_BRACKET:   return 0x21;
            case KeyEvent.VK_QUOTE:          return 0x27;
            case KeyEvent.VK_SEMICOLON:      return 0x29;
            case KeyEvent.VK_BACK_SLASH:     return 0x2A;
            case KeyEvent.VK_COMMA:          return 0x2B;
            case KeyEvent.VK_SLASH:          return 0x2C;
            case KeyEvent.VK_PERIOD:         return 0x2F;
            case KeyEvent.VK_BACK_QUOTE:     return 0x32;

            // Numeric keypad operators
            case KeyEvent.VK_DECIMAL:        return 0x41;
            case KeyEvent.VK_MULTIPLY:       return 0x43;
            case KeyEvent.VK_ADD:            return 0x45;
            case KeyEvent.VK_CLEAR:          return 0x47;
            case KeyEvent.VK_DIVIDE:         return 0x4B;
            case KeyEvent.VK_SUBTRACT:       return 0x4E;

            default:                         return UNKNOWN;
        }
    }
}
