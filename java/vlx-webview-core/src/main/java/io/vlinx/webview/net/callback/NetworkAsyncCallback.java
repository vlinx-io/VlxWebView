package io.vlinx.webview.net.callback;

import io.vlinx.webview.callback.AsyncCallback;
import io.vlinx.webview.callback.AsyncCallbackAction;

/** Asynchronous callback registered on {@code Network}, corresponding to {@code NetworkAsyncCallback} in JxBrowser. */
public interface NetworkAsyncCallback<P, R extends AsyncCallbackAction<?>> extends NetworkCallback, AsyncCallback<P, R> {
}
