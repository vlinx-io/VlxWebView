package io.vlinx.webview.javafx;

/** Controls this view's drag and drop. Call on the JavaFX application thread. */
public interface DragAndDrop {
    void enable();
    void disable();
    boolean isEnabled();
    /** Enables drags from outside the browser into its page. */
    void enableExternalDrag();
    void disableExternalDrag();
    boolean isExternalDragEnabled();
}
