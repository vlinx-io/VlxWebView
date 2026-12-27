package io.vlinx.webview.dialog;

/** Callback invoked on the browser instance event thread when a page triggers a JavaScript dialog. */
@FunctionalInterface
public interface JsDialogHandler {

    /**
     * Handles a JavaScript dialog request from the page.
     *
     * <p>Returning {@code null} or throwing an exception is treated as {@link JsDialogResponse#cancel()}
     * (exceptions are also logged to standard error) because <b>JavaScript execution on the page is
     * blocked waiting for a response</b>.
     */
    JsDialogResponse onDialog(JsDialogRequest request);
}
