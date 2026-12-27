package io.vlinx.webview.menu;

/**
 * Callback invoked when the engine requests a context menu to be displayed.
 *
 * <p>Invoked on the instance's event thread and <b>must return immediately</b>. Because an
 * interactive UI popup waits for user input, either dispatch the menu rendering to the UI thread
 * and immediately return {@link MenuChoice#cancel()}, or register an asynchronous handler via
 * {@link ContextMenus#setAsyncHandler} / {@link ContextMenus#setAsyncRequestHandler} so the choice
 * can be reported once the user responds.
 */
@FunctionalInterface
public interface ContextMenuHandler {

    MenuChoice onShow(ContextMenu menu);
}
