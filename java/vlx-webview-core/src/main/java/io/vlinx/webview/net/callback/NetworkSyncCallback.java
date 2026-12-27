package io.vlinx.webview.net.callback;

import io.vlinx.webview.callback.SyncCallback;

/** Synchronous callback registered on {@code Network}, corresponding to {@code NetworkSyncCallback} in JxBrowser. */
public interface NetworkSyncCallback<P, R> extends NetworkCallback, SyncCallback<P, R> {
}
