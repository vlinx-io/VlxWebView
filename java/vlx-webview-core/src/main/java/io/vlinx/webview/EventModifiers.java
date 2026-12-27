package io.vlinx.webview;

/**
 * Input modifier bitmask flags matching the corresponding bits of CEF's {@code cef_event_flags_t}.
 * The {@code modifiers} field in the wire protocol carries bitwise combinations of these flags directly.
 *
 * <p>APIs accepting raw modifier integers expect CEF bit encodings directly without translating
 * key-location bits into mouse-button flags. Applications and UI components referencing these
 * compile-time constants must be recompiled if constant values change.
 */
public final class EventModifiers {

    public static final int NONE = 0;
    public static final int SHIFT = 1 << 1;
    public static final int CONTROL = 1 << 2;
    public static final int ALT = 1 << 3;
    public static final int COMMAND = 1 << 7;
    /** AltGr (Right Alt), matching CEF's {@code EVENTFLAG_ALTGR_DOWN}. */
    public static final int ALT_GRAPH = 1 << 12;
    public static final int LEFT_BUTTON_DOWN = 1 << 4;
    public static final int MIDDLE_BUTTON_DOWN = 1 << 5;
    public static final int RIGHT_BUTTON_DOWN = 1 << 6;

    private EventModifiers() {
    }
}
