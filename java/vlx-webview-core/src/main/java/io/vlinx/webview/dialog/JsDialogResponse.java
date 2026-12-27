package io.vlinx.webview.dialog;

/**
 * Response to a JavaScript dialog request, corresponding to the {@code Action} types of
 * JxBrowser's dialog callbacks.
 *
 * <p>Semantics per dialog type:
 *
 * <ul>
 *   <li>{@code alert}: {@link #ok()} and {@link #cancel()} both dismiss the alert and resume execution.</li>
 *   <li>{@code confirm}: {@link #ok()} returns {@code true} to the page; {@link #cancel()} returns {@code false}.</li>
 *   <li>{@code prompt}: {@link #ok(String)} returns the supplied text to the page; {@link #cancel()} returns {@code null}.</li>
 *   <li>{@code beforeunload}: {@link #leave()} allows the navigation or reload; {@link #stay()} keeps the current page open.</li>
 * </ul>
 */
public final class JsDialogResponse {

    private static final int OK = 0;
    private static final int CANCEL = 1;

    private static final JsDialogResponse OK_EMPTY = new JsDialogResponse(OK, "");
    private static final JsDialogResponse CANCELED = new JsDialogResponse(CANCEL, "");

    private final int action;
    private final String text;

    private JsDialogResponse(int action, String text) {
        this.action = action;
        this.text = text;
    }

    /** Accepts the dialog (for {@code prompt}, submits an empty string). */
    public static JsDialogResponse ok() {
        return OK_EMPTY;
    }

    /** Accepts the dialog and returns {@code text} to a {@code prompt} dialog (ignored by other dialog types). */
    public static JsDialogResponse ok(String text) {
        return new JsDialogResponse(OK, text == null ? "" : text);
    }

    /** Cancels or dismisses the dialog. */
    public static JsDialogResponse cancel() {
        return CANCELED;
    }

    /** For {@code beforeunload}: allows the navigation or reload to proceed (equivalent to {@link #ok()}). */
    public static JsDialogResponse leave() {
        return OK_EMPTY;
    }

    /** For {@code beforeunload}: cancels navigation and stays on the current page (equivalent to {@link #cancel()}). */
    public static JsDialogResponse stay() {
        return CANCELED;
    }

    /** Internal wire action code matching {@code JsDialogAction} in the native host. */
    public int code() {
        return action;
    }

    /** Returns the input text supplied for a {@code prompt} dialog. */
    public String text() {
        return text;
    }
}
