package io.vlinx.webview.swt;

/** Controls this view's drag and drop. Call on its Display thread. */
public interface DragAndDrop {
    void enable();
    void disable();
    boolean isEnabled();
    /** Enables drags from outside the browser into its page. */
    void enableExternalDrag();
    void disableExternalDrag();
    boolean isExternalDragEnabled();
}
