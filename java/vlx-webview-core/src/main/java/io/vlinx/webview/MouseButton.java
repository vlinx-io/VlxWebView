package io.vlinx.webview;

/** Mouse button identifier, matching both the protocol {@code button} field and CEF's {@code cef_mouse_button_type_t}. */
public enum MouseButton {

    LEFT(0),
    MIDDLE(1),
    RIGHT(2);

    private final int code;

    MouseButton(int code) {
        this.code = code;
    }

    public int code() {
        return code;
    }
}
