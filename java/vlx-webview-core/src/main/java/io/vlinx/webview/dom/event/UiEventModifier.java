package io.vlinx.webview.dom.event;

import io.vlinx.webview.dom.Node;
import io.vlinx.webview.ui.KeyModifiers;

/**
 * A DOM UI event carrying keyboard modifier state, serving as the base class for mouse and
 * keyboard events.
 */
public class UiEventModifier extends Event {

    private final KeyModifiers keyModifiers;

    UiEventModifier(EventType type, Node target, Node currentTarget, EventPhase phase,
                    boolean bubbles, boolean cancelable, boolean trusted,
                    KeyModifiers keyModifiers) {
        super(type, target, currentTarget, phase, bubbles, cancelable, trusted);
        this.keyModifiers = keyModifiers;
    }

    /** Returns the keyboard modifiers that were active when the event occurred. */
    public KeyModifiers keyModifiers() {
        return keyModifiers;
    }
}
