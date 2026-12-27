package io.vlinx.webview.javafx.callback;

import io.vlinx.webview.javafx.BrowserView;
import io.vlinx.webview.view.WidgetHolder;

/**
 * Holds the actual public view used by a default presentation callback.
 * Subclasses schedule work on the view's toolkit thread and use the current
 * window owner. This base does not register or decide a Browser request.
 */
public abstract class DefaultCallback extends WidgetHolder<BrowserView> {
    protected DefaultCallback(BrowserView view) {
        super(view);
    }
}
