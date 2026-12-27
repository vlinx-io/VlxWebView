package io.vlinx.webview.ui.event;

import io.vlinx.webview.ui.KeyCode;
import io.vlinx.webview.ui.KeyLocation;
import io.vlinx.webview.ui.KeyModifiers;

/** Common interface for keyboard events dispatched via {@code Browser.dispatch}, aligned with JxBrowser's {@code ui.event.KeyEvent}. */
public interface KeyEvent {

    /** Returns the virtual key code. */
    KeyCode keyCode();

    /** Returns the active keyboard modifiers. */
    KeyModifiers keyModifiers();

    /** Returns the physical location of the key on the keyboard (left, right, numpad, etc.). */
    KeyLocation keyLocation();
}
