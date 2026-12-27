package io.vlinx.webview.browser.callback;

import io.vlinx.webview.callback.AsyncCallbackAction;
import java.util.function.Consumer;

/**
 * Invoked when a web page initiates printing via {@code window.print()}. Register with
 * {@code browser.set(PrintCallback.class, ...)}; corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.browser.callback.PrintCallback}.
 *
 * <p>The callback runs on a dedicated callback thread and may respond asynchronously from any thread.
 * If the callback throws an exception without responding, it defaults to {@code cancel()}. Responding
 * with {@link Action#print()} subsequently triggers {@link PrintHtmlCallback}.
 *
 * <p><b>Difference from JxBrowser:</b> only JavaScript {@code window.print()} calls are intercepted
 * (keyboard shortcuts do not route through this callback); {@link Action#showPrintPreview()} delegates
 * back to the engine's built-in print handler, which has no visible preview window in off-screen
 * rendering mode. When no callback is registered, {@code window.print()} is handled natively by the
 * engine.
 */
public interface PrintCallback extends BrowserAsyncCallback<PrintCallback.Params, PrintCallback.Action> {

    /** Parameters of the print request. */
    interface Params {
    }

    /** Callback response action; may only be invoked once. */
    final class Action extends AsyncCallbackAction<Action.Choice> {

        /** Print action choice selected by the callback. */
        public enum Choice { SHOW_PRINT_PREVIEW, PRINT, CANCEL }

        public Action(Consumer<Choice> consumer) {
            super(consumer);
        }

        /** Delegates to the engine's built-in print preview. */
        public void showPrintPreview() {
            respond(Choice.SHOW_PRINT_PREVIEW);
        }

        /** Prints directly without preview and invokes {@link PrintHtmlCallback} to select a printer. */
        public void print() {
            respond(Choice.PRINT);
        }

        /** Cancels printing. */
        public void cancel() {
            respond(Choice.CANCEL);
        }
    }
}
