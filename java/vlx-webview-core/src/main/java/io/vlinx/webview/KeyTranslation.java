package io.vlinx.webview;

import java.awt.event.KeyEvent;

/**
 * Translates a Swing key event into the four fields expected by CEF's {@code CefKeyEvent}.
 *
 * <h2>How CEF handles key events on macOS</h2>
 *
 * <p>Understanding CEF's macOS input pipeline explains how each field must be populated:
 * <b>on macOS, CEF does not consume our fields directly; instead it synthesizes a fake {@code NSEvent}
 * and feeds it into Chromium's standard macOS keyboard pipeline.</b> Synthesis uses three fields:
 * {@code native_key_code} as {@code NSEvent.keyCode}, {@code character} as {@code characters}, and
 * {@code unmodified_character} as {@code charactersIgnoringModifiers}.
 *
 * <p>Two strict requirements follow from this behavior:
 *
 * <p><b>1. {@code windows_key_code} is ignored on macOS.</b> The {@code KeyboardEvent.keyCode} observed
 * by the page is derived by Chromium from {@code NSEvent.keyCode}, regardless of what we pass here.
 * We still populate {@code windows_key_code} accurately because Windows and Linux rely on it,
 * <b>but when diagnosing a non-working key on macOS, inspect {@code native_key_code} first</b>.
 *
 * <p><b>2. When both {@code character} and {@code unmodified_character} are {@code 0}, CEF classifies
 * the event as a modifier-flags change ({@code NSEventTypeFlagsChanged})</b> rather than a normal key
 * press. If a regular key omits character values, CEF treats it like a Shift press: non-printable keys
 * (arrows, backspace) happen to survive through their key codes, <b>but letter keys produce
 * {@code KeyboardEvent.key === "Unidentified"} in the page</b>, breaking any page logic that inspects
 * {@code key}.
 *
 * <p>Therefore, <b>only pure modifier keys set character fields to {@code 0}; all other keys must supply
 * character values.</b> Non-printable keys use the Unicode private-use characters assigned by macOS AppKit
 * (such as the {@code 0xF700} range for arrow keys), matching a real {@code NSEvent}.
 */
public record KeyTranslation(int windowsKeyCode,
                             int nativeKeyCode,
                             char character,
                             char unmodifiedCharacter) {

    /** Private-use characters assigned to non-printable keys by macOS AppKit ({@code NSEvent.h}). */
    private static final char NS_UP_ARROW = 0xF700;
    private static final char NS_DOWN_ARROW = 0xF701;
    private static final char NS_LEFT_ARROW = 0xF702;
    private static final char NS_RIGHT_ARROW = 0xF703;
    private static final char NS_F1 = 0xF704;          // AppKit F1-F35 characters are contiguous.
    private static final char NS_INSERT = 0xF727;
    private static final char NS_FORWARD_DELETE = 0xF728;
    private static final char NS_HOME = 0xF729;
    private static final char NS_END = 0xF72B;
    private static final char NS_PAGE_UP = 0xF72C;
    private static final char NS_PAGE_DOWN = 0xF72D;
    private static final char NS_PRINT_SCREEN = 0xF72E;
    private static final char NS_SCROLL_LOCK = 0xF72F;
    private static final char NS_PAUSE = 0xF730;
    private static final char NS_HELP = 0xF746;
    /** macOS reports DEL (0x7F) rather than BS (0x08) for the Backspace key. */
    private static final char NS_BACKSPACE = 0x7F;

    /**
     * Translates a {@code keyPressed} or {@code keyReleased} event.
     *
     * @param event a press or release event; must not be {@code keyTyped}, which has no key code
     */
    public static KeyTranslation ofPressOrRelease(KeyEvent event) {
        return ofKeyCode(event.getKeyCode(), event.getKeyChar());
    }

    /**
     * Same as {@link #ofPressOrRelease(KeyEvent)} without requiring an AWT {@link KeyEvent} instance.
     *
     * <p><b>Why other UI toolkits share this entry point.</b> JavaFX, SWT, and Compose each define their
     * own key-code constants, but mapping to CEF's four fields (Windows virtual key code, platform native
     * key code, and AppKit private-use characters) is identical across toolkits. Rather than duplicating
     * four platform tables per toolkit, <b>each toolkit maps its own key codes to Swing {@code VK_*} codes</b>
     * as a common intermediate representation and delegates here.
     *
     * @param swingKeyCode key code in the {@link KeyEvent#getKeyCode()} numbering space
     * @param keyChar      typed character, or {@link KeyEvent#CHAR_UNDEFINED} if unknown
     */
    public static KeyTranslation ofKeyCode(int swingKeyCode, char keyChar) {
        int windows = WindowsKeyCodes.fromSwing(swingKeyCode);
        int native_ = NativeKeyCodes.fromSwing(swingKeyCode);
        if (isModifierKey(swingKeyCode)) {
            // Modifier keys are meant to take the flags-changed path, so zero characters are expected.
            return new KeyTranslation(windows, native_, '\0', '\0');
        }
        char unmodified = baseCharacter(swingKeyCode);
        char character = keyChar;
        if (character == KeyEvent.CHAR_UNDEFINED) {
            character = unmodified;
        }
        if (unmodified == '\0') {
            unmodified = character;
        }
        return new KeyTranslation(windows, native_, character, unmodified);
    }

    /** Pure modifier keys produce no character, which is how CEF identifies them as modifier transitions. */
    private static boolean isModifierKey(int swingCode) {
        return swingCode == KeyEvent.VK_SHIFT
                || swingCode == KeyEvent.VK_CONTROL
                || swingCode == KeyEvent.VK_ALT
                || swingCode == KeyEvent.VK_ALT_GRAPH
                || swingCode == KeyEvent.VK_META
                || swingCode == KeyEvent.VK_CAPS_LOCK;
    }

    /**
     * Returns the character produced by this key with no modifiers held ({@code NSEvent.charactersIgnoringModifiers}).
     * Chromium uses this value for shortcut matching (e.g. Shift+A matches against {@code 'a'}, not {@code 'A'}).
     *
     * @return unmodified character, or {@code '\0'} if unrecognized
     */
    private static char baseCharacter(int swingCode) {
        if (swingCode >= KeyEvent.VK_A && swingCode <= KeyEvent.VK_Z) {
            return (char) ('a' + (swingCode - KeyEvent.VK_A));
        }
        if (swingCode >= KeyEvent.VK_0 && swingCode <= KeyEvent.VK_9) {
            return (char) ('0' + (swingCode - KeyEvent.VK_0));
        }
        if (swingCode >= KeyEvent.VK_NUMPAD0 && swingCode <= KeyEvent.VK_NUMPAD9) {
            return (char) ('0' + (swingCode - KeyEvent.VK_NUMPAD0));
        }
        if (swingCode >= KeyEvent.VK_F1 && swingCode <= KeyEvent.VK_F12) {
            return (char) (NS_F1 + (swingCode - KeyEvent.VK_F1));
        }
        if (swingCode >= KeyEvent.VK_F13 && swingCode <= KeyEvent.VK_F24) {
            return (char) (NS_F1 + 12 + (swingCode - KeyEvent.VK_F13));
        }
        switch (swingCode) {
            case KeyEvent.VK_ENTER:          return '\r';   // Chromium expects CR ('\r'), not LF ('\n')
            case KeyEvent.VK_TAB:            return '\t';
            case KeyEvent.VK_SPACE:          return ' ';
            case KeyEvent.VK_ESCAPE:         return 0x1B;
            case KeyEvent.VK_BACK_SPACE:     return NS_BACKSPACE;
            case KeyEvent.VK_DELETE:         return NS_FORWARD_DELETE;
            case KeyEvent.VK_INSERT:         return NS_INSERT;
            case KeyEvent.VK_HOME:           return NS_HOME;
            case KeyEvent.VK_END:            return NS_END;
            case KeyEvent.VK_PAGE_UP:        return NS_PAGE_UP;
            case KeyEvent.VK_PAGE_DOWN:      return NS_PAGE_DOWN;
            case KeyEvent.VK_UP:             return NS_UP_ARROW;
            case KeyEvent.VK_DOWN:           return NS_DOWN_ARROW;
            case KeyEvent.VK_LEFT:           return NS_LEFT_ARROW;
            case KeyEvent.VK_RIGHT:          return NS_RIGHT_ARROW;
            case KeyEvent.VK_PRINTSCREEN:    return NS_PRINT_SCREEN;
            case KeyEvent.VK_SCROLL_LOCK:    return NS_SCROLL_LOCK;
            case KeyEvent.VK_PAUSE:          return NS_PAUSE;
            case KeyEvent.VK_HELP:           return NS_HELP;

            case KeyEvent.VK_SEMICOLON:      return ';';
            case KeyEvent.VK_EQUALS:         return '=';
            case KeyEvent.VK_COMMA:          return ',';
            case KeyEvent.VK_MINUS:          return '-';
            case KeyEvent.VK_PERIOD:         return '.';
            case KeyEvent.VK_SLASH:          return '/';
            case KeyEvent.VK_BACK_QUOTE:     return '`';
            case KeyEvent.VK_OPEN_BRACKET:   return '[';
            case KeyEvent.VK_BACK_SLASH:     return '\\';
            case KeyEvent.VK_CLOSE_BRACKET:  return ']';
            case KeyEvent.VK_QUOTE:          return '\'';
            case KeyEvent.VK_MULTIPLY:       return '*';
            case KeyEvent.VK_ADD:            return '+';
            case KeyEvent.VK_SUBTRACT:       return '-';
            case KeyEvent.VK_DECIMAL:        return '.';
            case KeyEvent.VK_DIVIDE:         return '/';
            default:                         return '\0';
        }
    }
}
