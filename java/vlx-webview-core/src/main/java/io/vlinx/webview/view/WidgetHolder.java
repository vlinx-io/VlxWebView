package io.vlinx.webview.view;

import java.util.Objects;

/** Holds a UI toolkit widget reference for derived presentation callbacks. */
public abstract class WidgetHolder<T> {
    private final T widget;

    /** Stores a non-null widget; widget threading and resource disposal remain managed by the caller. */
    protected WidgetHolder(T widget) {
        this.widget = Objects.requireNonNull(widget, "widget");
    }

    /** Returns the widget passed at construction without copying or transferring ownership. */
    protected final T widget() {
        return widget;
    }
}
