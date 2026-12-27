package io.vlinx.webview.browser.callback;

import io.vlinx.webview.callback.AsyncCallbackAction;
import io.vlinx.webview.print.PdfPrinter;
import io.vlinx.webview.print.Printer;
import io.vlinx.webview.print.Printers;
import io.vlinx.webview.print.SystemPrinter;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Invoked to select a printer for printing an HTML web page after {@link PrintCallback} responds with
 * {@code print()}. Register with {@code browser.set(PrintHtmlCallback.class, ...)}; corresponds to
 * JxBrowser's {@code com.teamdev.jxbrowser.browser.callback.PrintHtmlCallback}.
 *
 * <p>Typical usage: obtain a printer from {@link Params#printers()}, configure settings via
 * {@code printJob().settings()} and call {@code apply()}, subscribe to {@code PrintCompleted} on the
 * print job, and finally call {@link Action#proceed(Printer)}. Settings that have not been applied via
 * {@code apply()} do not take effect and fall back to default settings.
 *
 * <p>The callback runs on a dedicated callback thread and may respond asynchronously from any thread.
 * If no callback is registered, or if the callback throws an exception without responding, it defaults
 * to {@code cancel()}.
 */
public interface PrintHtmlCallback extends BrowserAsyncCallback<PrintHtmlCallback.Params, PrintHtmlCallback.Action> {

    /** Parameters of the HTML print job request. */
    interface Params {

        /** Available printers, including the built-in "Save as PDF" printer and system printers. */
        Printers<PdfPrinter.HtmlSettings, SystemPrinter.HtmlSettings> printers();
    }

    /** Callback response action; may only be invoked once. Responding with {@code null} cancels printing. */
    final class Action extends AsyncCallbackAction<Printer<?>> {

        public Action(Consumer<Printer<?>> consumer) {
            super(consumer);
        }

        /**
         * Proceeds with printing using the given printer.
         *
         * @throws NullPointerException if {@code printer} is {@code null}
         */
        public void proceed(Printer<?> printer) {
            respond(Objects.requireNonNull(printer, "printer"));
        }

        /** Cancels printing. */
        public void cancel() {
            respond(null);
        }
    }
}
