package io.vlinx.webview.permission.callback;

import io.vlinx.webview.callback.AsyncCallback;
import io.vlinx.webview.callback.AsyncCallbackAction;

/** Asynchronous callback registered on {@code Permissions}, corresponding to JxBrowser's {@code PermissionsAsyncCallback}. */
public interface PermissionsAsyncCallback<P, R extends AsyncCallbackAction<?>> extends PermissionsCallback, AsyncCallback<P, R> {
}
