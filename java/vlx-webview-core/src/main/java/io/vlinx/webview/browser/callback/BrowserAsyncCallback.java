package io.vlinx.webview.browser.callback;

import io.vlinx.webview.callback.AsyncCallback;
import io.vlinx.webview.callback.AsyncCallbackAction;

/** Asynchronous callback registered on a {@code Browser}; corresponds to JxBrowser's {@code BrowserAsyncCallback}. */
public interface BrowserAsyncCallback<P, R extends AsyncCallbackAction<?>> extends BrowserCallback, AsyncCallback<P, R> {
}
