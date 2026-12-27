package io.vlinx.webview.callback;

/** Synchronous callback that returns a result immediately, corresponding to JxBrowser's {@code com.teamdev.jxbrowser.callback.SyncCallback}. */
public interface SyncCallback<P, R> extends Callback {

    /** Computes and returns the response for the given parameters. */
    R on(P params);
}
