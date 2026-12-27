package io.vlinx.webview.dialog;

/** Kind of JavaScript dialog triggered by a web page. */
public enum JsDialogType {
    /** {@code alert(...)}: informational message with a single acknowledgment action. */
    ALERT,
    /** {@code confirm(...)}: returns {@code true} when accepted or {@code false} when canceled. */
    CONFIRM,
    /** {@code prompt(...)}: returns the entered text when accepted or {@code null} when canceled. */
    PROMPT,
    /** {@code beforeunload} confirmation triggered when navigating away from or reloading the page. */
    BEFORE_UNLOAD;

    public static JsDialogType fromCode(int code) {
        return switch (code) {
            case 0 -> ALERT;
            case 1 -> CONFIRM;
            case 2 -> PROMPT;
            case 3 -> BEFORE_UNLOAD;
            default -> throw new IllegalArgumentException("Unknown dialog type code: " + code);
        };
    }
}
