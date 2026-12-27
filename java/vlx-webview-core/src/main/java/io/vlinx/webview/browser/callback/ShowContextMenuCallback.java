package io.vlinx.webview.browser.callback;

import io.vlinx.webview.Browser;
import io.vlinx.webview.callback.AsyncCallbackAction;
import io.vlinx.webview.frame.Frame;
import io.vlinx.webview.media.MediaType;
import io.vlinx.webview.menu.ContextMenuContentType;
import io.vlinx.webview.menu.ContextMenuItem;
import io.vlinx.webview.menu.SpellCheckMenu;
import io.vlinx.webview.ui.Point;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Invoked when a context menu is requested on a web page (typically via right-click). Register with
 * {@code browser.set(ShowContextMenuCallback.class, ...)}; corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.browser.callback.ShowContextMenuCallback}.
 *
 * <p>The caller renders the custom menu UI and must invoke either {@link Action#select(ContextMenuItem)}
 * or {@link Action#close()} once an item is chosen or the menu is dismissed. Registering this callback
 * suppresses the UI toolkit widget's default context menu; if the callback throws an exception without
 * responding, it defaults to {@code close()}.
 *
 * <p><b>Difference from JxBrowser:</b> Chrome extension context menu items are not supported, so
 * {@link Params#extensionMenuItems()} is always empty; for context menus triggered inside a subframe,
 * {@link Params#locationInFrame()} equals {@link Params#location()}.
 */
public interface ShowContextMenuCallback extends BrowserAsyncCallback<ShowContextMenuCallback.Params, ShowContextMenuCallback.Action> {

    /** Parameters describing the context menu invocation. */
    interface Params {

        /** Browser instance on which the context menu was requested. */
        Browser browser();

        /** Frame in which the context menu was triggered, if available. */
        Optional<Frame> frame();

        /** Click location relative to the top-left corner of the browser view. */
        Point location();

        /** Click location relative to the top-left corner of the target frame. */
        Point locationInFrame();

        /** Target URL of the clicked hyperlink, or an empty string if no link was clicked. */
        String linkUrl();

        /** Visible text of the clicked hyperlink, or an empty string if no link was clicked. */
        String linkText();

        /** Source URL of the clicked media or image element, or an empty string if none. */
        String srcUrl();

        /** Top-level page URL. */
        String pageUrl();

        /** URL of the target frame (equals {@link #pageUrl()} when triggered in the main frame). */
        String frameUrl();

        /** Returns {@code true} if the context menu was triggered in the main frame. */
        boolean isMainFrame();

        /** Currently selected text, or an empty string if nothing is selected (on macOS, right-clicking selects the word under the cursor first). */
        String selectedText();

        /** Character encoding of the target frame, e.g. {@code "UTF-8"}. */
        String frameCharset();

        /** Media type of the element under the cursor. */
        MediaType mediaType();

        /** Context menu items contributed by Chrome extensions. */
        List<ContextMenuItem> extensionMenuItems();

        /** Spell-checking information and suggestions for the word under the cursor. */
        SpellCheckMenu spellCheckMenu();

        /** Content type flags describing what was clicked. */
        List<ContextMenuContentType> contentTypes();
    }

    /** Callback response action; may only be invoked once. */
    final class Action extends AsyncCallbackAction<ContextMenuItem> {

        public Action(Consumer<ContextMenuItem> consumer) {
            super(consumer);
        }

        /**
         * Notifies the engine that the user selected the given item from {@link Params#extensionMenuItems()}.
         *
         * @throws NullPointerException if {@code item} is {@code null}
         */
        public void select(ContextMenuItem item) {
            respond(java.util.Objects.requireNonNull(item, "item"));
        }

        /** Notifies the engine that the context menu was closed without selecting an extension item. */
        public void close() {
            respond(null);
        }
    }
}
