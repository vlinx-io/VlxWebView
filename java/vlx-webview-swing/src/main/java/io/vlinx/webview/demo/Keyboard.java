package io.vlinx.webview.demo;

import java.awt.Component;
import java.awt.Robot;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.List;

/**
 * Keyboard driver utility for Swing acceptance suites, supporting two dispatch modes for the same test cases.
 *
 * <h2>Synthetic Events (default)</h2>
 *
 * Constructs Swing {@link KeyEvent} instances directly and dispatches them to the target component.
 * <b>Exercises the entire pipeline from Swing listeners downward</b>: keycode mapping, three-event
 * decomposition, control channel serialization, host translation, and CEF delivery, without requiring
 * OS Accessibility permissions.
 *
 * <h2>Robot (enabled via {@code -Dvlxwebview.robot})</h2>
 *
 * Uses {@link Robot} to inject OS-level keystrokes end-to-end. Requires macOS Accessibility permissions
 * for the launching terminal or IDE; if not granted, OS events are silently dropped.
 */
final class Keyboard {

    /** A single keystroke: Swing keyCode, typed character ({@link KeyEvent#CHAR_UNDEFINED} if none), and modifiers. */
    record Stroke(int keyCode, char keyChar, int modifiers) {
    }

    private final Component target;
    private final Robot robot;

    private Keyboard(Component target, Robot robot) {
        this.target = target;
        this.robot = robot;
    }

    static Keyboard forComponent(Component target) throws Exception {
        boolean useRobot = System.getProperty("vlxwebview.robot") != null;
        return new Keyboard(target, useRobot ? new Robot() : null);
    }

    boolean usingRobot() {
        return robot != null;
    }

    /** Types a string of characters (letters, digits, spaces, and common ASCII punctuation). */
    void type(String text) throws Exception {
        for (char c : text.toCharArray()) {
            stroke(strokeFor(c));
        }
    }

    /** Presses a function or editing key, e.g., {@code stroke(KeyEvent.VK_BACK_SPACE, 0)}. */
    void stroke(int keyCode, int modifiers) throws Exception {
        stroke(new Stroke(keyCode, typedCharacterFor(keyCode), modifiers));
    }

    /**
     * Returns the character emitted in AWT's accompanying {@code keyTyped} event for a function key on macOS.
     *
     * <p>Synthetic events must mirror real AWT dispatch sequences accurately; in particular, Enter
     * emits {@code keyTyped} with {@code '\n'}, which multiline textareas rely on for line breaks.
     *
     * @return the typed character, or {@link KeyEvent#CHAR_UNDEFINED} for keys that do not emit {@code keyTyped}
     */
    private static char typedCharacterFor(int keyCode) {
        return switch (keyCode) {
            case KeyEvent.VK_ENTER -> '\n';
            case KeyEvent.VK_TAB -> '\t';
            case KeyEvent.VK_BACK_SPACE -> '\b';
            case KeyEvent.VK_ESCAPE -> 0x1B;
            case KeyEvent.VK_DELETE -> 0x7F;
            case KeyEvent.VK_SPACE -> ' ';
            // Navigation keys (arrows, Home/End, function keys) do not emit keyTyped in AWT.
            default -> KeyEvent.CHAR_UNDEFINED;
        };
    }

    void stroke(Stroke stroke) throws Exception {
        if (robot != null) {
            robotStroke(stroke);
        } else {
            synthesize(stroke);
        }
        // Give the writer thread, host UI thread, and renderer a brief pacing interval before the next stroke.
        Thread.sleep(12);
    }

    /**
     * Dispatches synthetic Swing {@code KEY_PRESSED}, optional {@code KEY_TYPED}, and {@code KEY_RELEASED}
     * events matching AWT's native event sequence.
     */
    private void synthesize(Stroke stroke) throws Exception {
        long when = System.currentTimeMillis();
        List<KeyEvent> events = new ArrayList<>(3);
        events.add(new KeyEvent(target, KeyEvent.KEY_PRESSED, when, stroke.modifiers(),
                stroke.keyCode(), KeyEvent.CHAR_UNDEFINED));
        if (stroke.keyChar() != KeyEvent.CHAR_UNDEFINED) {
            // KEY_TYPED requires VK_UNDEFINED; passing any other keyCode throws IllegalArgumentException.
            events.add(new KeyEvent(target, KeyEvent.KEY_TYPED, when, stroke.modifiers(),
                    KeyEvent.VK_UNDEFINED, stroke.keyChar()));
        }
        events.add(new KeyEvent(target, KeyEvent.KEY_RELEASED, when, stroke.modifiers(),
                stroke.keyCode(), KeyEvent.CHAR_UNDEFINED));
        for (KeyEvent event : events) {
            javax.swing.SwingUtilities.invokeAndWait(() -> target.dispatchEvent(event));
        }
    }

    private void robotStroke(Stroke stroke) {
        List<Integer> modifierKeys = new ArrayList<>();
        if ((stroke.modifiers() & InputEvent.SHIFT_DOWN_MASK) != 0) {
            modifierKeys.add(KeyEvent.VK_SHIFT);
        }
        if ((stroke.modifiers() & InputEvent.META_DOWN_MASK) != 0) {
            modifierKeys.add(KeyEvent.VK_META);
        }
        if ((stroke.modifiers() & InputEvent.CTRL_DOWN_MASK) != 0) {
            modifierKeys.add(KeyEvent.VK_CONTROL);
        }
        if ((stroke.modifiers() & InputEvent.ALT_DOWN_MASK) != 0) {
            modifierKeys.add(KeyEvent.VK_ALT);
        }
        modifierKeys.forEach(robot::keyPress);
        robot.keyPress(stroke.keyCode());
        robot.keyRelease(stroke.keyCode());
        for (int i = modifierKeys.size() - 1; i >= 0; i--) {
            robot.keyRelease(modifierKeys.get(i));
        }
    }

    /** Resolves the Swing keyCode and Shift modifier needed to type {@code c}. */
    static Stroke strokeFor(char c) {
        int keyCode = KeyEvent.getExtendedKeyCodeForChar(c);
        if (keyCode == KeyEvent.VK_UNDEFINED) {
            throw new IllegalArgumentException("Unsupported character for keystroke: " + c);
        }
        int modifiers = Character.isUpperCase(c) ? InputEvent.SHIFT_DOWN_MASK : 0;
        return new Stroke(keyCode, c, modifiers);
    }
}
