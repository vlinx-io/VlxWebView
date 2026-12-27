package io.vlinx.webview.browser.callback;

import io.vlinx.webview.callback.SyncCallback;

/** Synchronous callback registered on a {@code Browser} that returns a response immediately; corresponds to JxBrowser's {@code BrowserSyncCallback}. */
public interface BrowserSyncCallback<P, R> extends BrowserCallback, SyncCallback<P, R> {
}
