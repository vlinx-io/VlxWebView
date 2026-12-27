package io.vlinx.webview.javafx;

import io.vlinx.webview.EventModifiers;
import javafx.scene.input.GestureEvent;
import javafx.scene.input.InputEvent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseEvent;

/**
 * Translates JavaFX key codes into Swing/AWT virtual key codes so core {@code KeyTranslation} can
 * handle platform key mapping uniformly.
 *
 * <h2>Why Only One Explicit Mapping Is Needed</h2>
 *
 * <p>JavaFX's {@link KeyCode#getCode()} shares the <b>exact same numeric values</b> as AWT's
 * {@code KeyEvent.VK_*}. Every one of the 177 identically named constants matches 1-to-1, and even
 * differently named constants align numerically: JavaFX {@code CAPS} and AWT {@code VK_CAPS_LOCK}
 * are both {@code 20}, and JavaFX {@code DIGIT0}..{@code DIGIT9} ({@code 48}..{@code 57}) match
 * AWT {@code VK_0}..{@code VK_9}.
 *
 * <p>Only <b>one key requires special handling</b>: the macOS Command key is reported by JavaFX as
 * {@link KeyCode#COMMAND} ({@code 768}), whereas AWT uses {@code VK_META} ({@code 157}). Without
 * remapping it, pages receive a non-existent key code and Command shortcuts fail.
 *
 * <p>All other keys pass {@code getCode()} straight through. Downstream translation -- Windows
 * virtual key codes, macOS native hardware key codes, and {@code NSEvent} private-use characters --
 * lives in core {@code KeyTranslation} and is shared across all four UI toolkits.
 */
final class FxKeys {

    /** AWT's {@code VK_META}, written literally to avoid importing {@code java.awt}. */
    private static final int VK_META = 0x9D;

    /** AWT's {@code KeyEvent.CHAR_UNDEFINED}, indicating that the key event carries no printable character. */
    static final char CHAR_UNDEFINED = 0xFFFF;

    private FxKeys() {
    }

    /**
     * @return the corresponding Swing virtual key code, or {@code 0} for unrecognized codes such as
     *         {@link KeyCode#UNDEFINED} (core treats {@code 0} as an unknown key while still delivering typed characters)
     */
    static int toSwingKeyCode(KeyCode code) {
        if (code == KeyCode.COMMAND) {
            return VK_META;
        }
        int value = code.getCode();
        return value > 0 ? value : 0;
    }

    /**
     * Extracts the character associated with a key press or release event. JavaFX populates
     * {@code getText()} on press and release events; function keys yield an empty string, in which
     * case {@link #CHAR_UNDEFINED} is returned so core can synthesize any platform character.
     */
    static char characterOf(KeyEvent event) {
        String text = event.getText();
        return text == null || text.isEmpty() ? CHAR_UNDEFINED : text.charAt(0);
    }

    /** Converts public keyboard modifier and mouse button state into core {@link EventModifiers} flags. */
    static int modifiersOf(InputEvent event) {
        boolean shift;
        boolean control;
        boolean alt;
        boolean meta;
        if (event instanceof KeyEvent key) {
            shift = key.isShiftDown();
            control = key.isControlDown();
            alt = key.isAltDown();
            meta = key.isMetaDown();
        } else if (event instanceof MouseEvent mouse) {
            shift = mouse.isShiftDown();
            control = mouse.isControlDown();
            alt = mouse.isAltDown();
            meta = mouse.isMetaDown();
        } else if (event instanceof GestureEvent gesture) {
            // Mouse wheel events arrive as ScrollEvent, which extends GestureEvent rather than MouseEvent.
            shift = gesture.isShiftDown();
            control = gesture.isControlDown();
            alt = gesture.isAltDown();
            meta = gesture.isMetaDown();
        } else {
            return EventModifiers.NONE;
        }
        int modifiers = EventModifiers.NONE;
        if (shift) {
            modifiers |= EventModifiers.SHIFT;
        }
        if (control) {
            modifiers |= EventModifiers.CONTROL;
        }
        if (alt) {
            modifiers |= EventModifiers.ALT;
        }
        if (meta) {
            modifiers |= EventModifiers.COMMAND;
        }
        if (event instanceof MouseEvent mouse) {
            if (mouse.isPrimaryButtonDown()) {
                modifiers |= EventModifiers.LEFT_BUTTON_DOWN;
            }
            if (mouse.isMiddleButtonDown()) {
                modifiers |= EventModifiers.MIDDLE_BUTTON_DOWN;
            }
            if (mouse.isSecondaryButtonDown()) {
                modifiers |= EventModifiers.RIGHT_BUTTON_DOWN;
            }
        }
        return modifiers;
    }
}
