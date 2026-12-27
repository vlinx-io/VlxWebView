package io.vlinx.webview.menu;

import java.util.List;

/**
 * A context menu model provided by the browser engine. Render the items using your UI toolkit and
 * report the selected {@link ContextMenuItem#commandId()} via {@link MenuChoice#select(int)} so
 * the engine executes the corresponding action (such as Back, Copy, or View Source).
 *
 * <p><b>A reply is mandatory.</b> If left unanswered, the page assumes the menu is still open and
 * subsequent pointer clicks will not reach the page. Reply with {@link MenuChoice#cancel()} when
 * the user dismisses the menu.
 *
 * @param id    unique identifier for this menu request, echoed back when replying
 * @param items menu items in the display order supplied by the engine
 */
public record ContextMenu(long id, List<ContextMenuItem> items) {

    public ContextMenu {
        items = List.copyOf(items);
    }
}
