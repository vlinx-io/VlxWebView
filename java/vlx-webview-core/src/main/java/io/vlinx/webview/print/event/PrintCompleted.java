package io.vlinx.webview.print.event;

/** Event fired when a print job finishes. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.print.event.PrintCompleted}. */
public interface PrintCompleted extends PrintJobEvent {

    /** Returns {@code true} if the print job completed successfully. */
    boolean isSuccess();
}
