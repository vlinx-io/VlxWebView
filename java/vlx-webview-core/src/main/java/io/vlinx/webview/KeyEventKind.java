package io.vlinx.webview;

/** Keyboard event kind, matching CEF's {@code cef_key_event_type_t}. */
public enum KeyEventKind {

    /** Key press processed for keyboard shortcuts before reaching the page. */
    RAW_KEY_DOWN(0),
    KEY_DOWN(1),
    KEY_UP(2),
    /** Character input event, where the {@code character} field carries the typed character. */
    CHAR(3);

    private final int code;

    KeyEventKind(int code) {
        this.code = code;
    }

    public int code() {
        return code;
    }
}
