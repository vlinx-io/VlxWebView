package io.vlinx.webview.callback;

/**
 * Asynchronous callback that responds either immediately or at a later time, corresponding to JxBrowser's
 * {@code com.teamdev.jxbrowser.callback.AsyncCallback}. Receives parameters and a {@code tell} action object,
 * which may be invoked immediately or retained to respond later from another thread, at most once.
 */
public interface AsyncCallback<P, R extends AsyncCallbackAction<?>> extends Callback {

    void on(P params, R tell);
}
